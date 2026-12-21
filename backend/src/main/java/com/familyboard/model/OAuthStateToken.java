package com.familyboard.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.util.UUID;

/** Short-lived, single-use Google OAuth connect/callback state. */
@Entity
public class OAuthStateToken {
  @Id public UUID id = UUID.randomUUID();
  @Column(unique = true, length = 64) public String tokenHash;
  public UUID familyId;
  public String memberName;
  public String sources;
  public String purpose;
  public long expiresAtMillis;
  public Long usedAtMillis;
}
