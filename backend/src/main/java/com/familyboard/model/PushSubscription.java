package com.familyboard.model;
import jakarta.persistence.*;
import java.util.UUID;

// One browser/phone web-push subscription for a family board.
// endpoint is unique per browser install; p256dh/auth are the
// subscription keys the push service needs to encrypt payloads.
@Entity
public class PushSubscription {
  @Id public UUID id = UUID.randomUUID();
  public UUID familyId;
  @Column(unique = true, length = 2048) public String endpoint;
  @Column(length = 512) public String p256dh;
  @Column(length = 512) public String auth;
}
