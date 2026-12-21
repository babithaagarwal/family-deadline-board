package com.familyboard.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.util.UUID;

// One-time handoff from browser to Home Screen app. iOS gives the
// installed app separate storage from Safari, so a logged-in board
// used to ask for the family code again after Add to Home Screen.
// Instead the browser asks for a handoff token, puts it in the page
// URL before the user taps Add, and the installed app redeems it
// once to land straight on the board. Only the SHA-256 hash is
// stored; the raw token exists only in that URL.
@Entity
public class HomeHandoffToken {
  @Id public UUID id = UUID.randomUUID();
  @Column(unique = true, length = 64)
  public String tokenHash;
  public UUID familyId;
  public long expiresAtMillis;
  public Long usedAtMillis;
}
