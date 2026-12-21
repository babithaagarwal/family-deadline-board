package com.familyboard.service;

import com.familyboard.exception.ApiException;
import com.familyboard.model.FamilyAccessToken;
import com.familyboard.repository.FamilyAccessTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues family access tokens and checks the family authenticated by
 * Spring Security. A family UUID identifies a board; it does not
 * authorize access. Raw tokens are returned only when a session is
 * established and only SHA-256 hashes are stored.
 */
@Service
@Transactional
public class FamilyAccessService {
  private final FamilyAccessTokenRepository tokens;

  public FamilyAccessService(FamilyAccessTokenRepository tokens) {
    this.tokens = tokens;
  }

  public String issue(UUID familyId) {
    byte[] raw = new byte[32];
    new SecureRandom().nextBytes(raw);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    FamilyAccessToken row = new FamilyAccessToken();
    row.tokenHash = sha256Hex(token);
    row.familyId = familyId;
    row.createdAtMillis = System.currentTimeMillis();
    tokens.save(row);
    return token;
  }

  /** Family id authenticated by Spring Security for this request. */
  public UUID currentFamilyId() {
    Authentication authentication =
        SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null || !authentication.isAuthenticated()
        || !(authentication.getPrincipal() instanceof UUID familyId)) {
      throw unauthorized();
    }
    return familyId;
  }

  public UUID require(UUID familyId) {
    UUID authenticated = currentFamilyId();
    if (!authenticated.equals(familyId)) throw unauthorized();
    return authenticated;
  }

  public UUID requireAny() {
    return currentFamilyId();
  }

  private static ApiException unauthorized() {
    return new ApiException(HttpStatus.UNAUTHORIZED,
        "Log in with your family code again");
  }

  public static String sha256Hex(String value) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(value.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder();
      for (byte b : digest) hex.append(String.format("%02x", b));
      return hex.toString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
