package com.familyboard.model;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.util.UUID;
@Entity
public class Family {
  @Id public UUID id = UUID.randomUUID();
  public String name;
  @Column(unique=true) public String inviteCode;
  public String recoveryEmail;
  // Google OAuth refresh token for read-only Gmail/Calendar sync.
  // Server-side only: never serialized in API responses.
  @JsonIgnore
  @Column(length=2048)
  public String googleRefreshToken;
  // Which Google sources were granted at connect time, comma-separated:
  // "gmail", "calendar", or "gmail,calendar". Server-side only.
  @JsonIgnore
  public String googleSources;
}
