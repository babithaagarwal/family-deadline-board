package com.familyboard.config;

import com.familyboard.security.FamilyAccessTokenAuthenticationFilter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Stateless Spring Security configuration. Only session-establishing,
 * one-time-link, feedback, and API-documentation routes are public;
 * every board operation requires a family access token.
 */
@Configuration
public class SecurityConfig {
  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      FamilyAccessTokenAuthenticationFilter familyAccessFilter)
      throws Exception {
    return http
        .csrf(csrf -> csrf.disable())
        .cors(cors -> {})
        .sessionManagement(session -> session
            .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(auth -> auth
            .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
            .requestMatchers(HttpMethod.POST,
                "/api/families", "/api/families/recover",
                "/api/home-handoff/redeem", "/api/feedback").permitAll()
            .requestMatchers(HttpMethod.GET,
                "/api/families/join/**", "/api/google/connect",
                "/api/google/callback", "/openapi.yaml",
                "/swagger-ui/**", "/swagger-ui.html").permitAll()
            .anyRequest().authenticated())
        .exceptionHandling(errors -> errors
            .authenticationEntryPoint((request, response, exception) -> {
              response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
              response.setContentType("application/json");
              response.getWriter().write(
                  "{\"error\":\"Log in with your family code again\"}");
            })
            .accessDeniedHandler((request, response, exception) -> {
              response.setStatus(HttpServletResponse.SC_FORBIDDEN);
              response.setContentType("application/json");
              response.getWriter().write("{\"error\":\"Forbidden\"}");
            }))
        .addFilterBefore(familyAccessFilter,
            UsernamePasswordAuthenticationFilter.class)
        .build();
  }
}
