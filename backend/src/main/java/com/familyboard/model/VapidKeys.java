package com.familyboard.model;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;

// Singleton row (id = 1) holding the auto-generated VAPID keypair,
// created once on first use when VAPID_PUBLIC_KEY/VAPID_PRIVATE_KEY
// env vars are unset, then reused across restarts so existing push
// subscriptions (tied to the public key) keep working. The private
// key never leaves the server.
@Entity
@Table(name = "vapid_keys")
public class VapidKeys {
  @Id public Long id = 1L;
  @Column(length = 512) public String publicKey;
  @JsonIgnore @Column(length = 512) public String privateKey;
}
