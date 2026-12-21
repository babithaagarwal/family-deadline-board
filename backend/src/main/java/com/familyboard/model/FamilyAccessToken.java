package com.familyboard.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.util.UUID;

/** Hashed Bearer credential for one signed-in device/session. */
@Entity
public class FamilyAccessToken {
  @Id public UUID id = UUID.randomUUID();
  @Column(unique = true, length = 64) public String tokenHash;
  public UUID familyId;
  public long createdAtMillis;
  public Long lastUsedAtMillis;
}
