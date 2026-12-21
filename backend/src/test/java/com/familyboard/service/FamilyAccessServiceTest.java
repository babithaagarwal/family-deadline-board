package com.familyboard.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.familyboard.exception.ApiException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class FamilyAccessServiceTest {
  private final FamilyAccessService access = new FamilyAccessService(null);

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void familyIdAloneDoesNotAuthorize() {
    ApiException ex = assertThrows(ApiException.class,
        () -> access.require(UUID.randomUUID()));
    assertEquals(HttpStatus.UNAUTHORIZED, ex.status());
  }

  @Test
  void tokenForAnotherFamilyDoesNotAuthorize() {
    UUID authenticated = UUID.randomUUID();
    SecurityContextHolder.getContext().setAuthentication(
        new UsernamePasswordAuthenticationToken(authenticated, null,
            java.util.List.of(new SimpleGrantedAuthority("ROLE_FAMILY"))));
    assertEquals(authenticated, access.require(authenticated));
    ApiException ex = assertThrows(ApiException.class,
        () -> access.require(UUID.randomUUID()));
    assertEquals(HttpStatus.UNAUTHORIZED, ex.status());
  }
}
