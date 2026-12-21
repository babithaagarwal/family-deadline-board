package com.familyboard.security;

import com.familyboard.model.FamilyAccessToken;
import com.familyboard.repository.FamilyAccessTokenRepository;
import com.familyboard.service.FamilyAccessService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Spring Security authentication for SnapNudge's family access tokens.
 * The authenticated principal is the family UUID; services compare it
 * with the requested board so one family's token cannot access another.
 */
@Component
public class FamilyAccessTokenAuthenticationFilter
    extends OncePerRequestFilter {
  private final FamilyAccessTokenRepository tokens;

  public FamilyAccessTokenAuthenticationFilter(
      FamilyAccessTokenRepository tokens) {
    this.tokens = tokens;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request,
                                  HttpServletResponse response,
                                  FilterChain filterChain)
      throws ServletException, IOException {
    String token = bearerToken(request.getHeader("Authorization"));
    if (token != null
        && SecurityContextHolder.getContext().getAuthentication() == null) {
      tokens.findByTokenHash(FamilyAccessService.sha256Hex(token))
          .ifPresent(row -> {
            touch(row);
            var authentication = new UsernamePasswordAuthenticationToken(
                row.familyId, null,
                List.of(new SimpleGrantedAuthority("ROLE_FAMILY")));
            SecurityContextHolder.getContext()
                .setAuthentication(authentication);
          });
    }
    filterChain.doFilter(request, response);
  }

  private void touch(FamilyAccessToken row) {
    long now = System.currentTimeMillis();
    if (row.lastUsedAtMillis == null
        || now - row.lastUsedAtMillis > 24L * 60 * 60 * 1000) {
      row.lastUsedAtMillis = now;
      tokens.save(row);
    }
  }

  private static String bearerToken(String authorization) {
    if (authorization == null) return null;
    String value = authorization.trim();
    if (!value.regionMatches(true, 0, "Bearer ", 0, 7)) return null;
    String token = value.substring(7).trim();
    return token.isBlank() ? null : token;
  }
}
