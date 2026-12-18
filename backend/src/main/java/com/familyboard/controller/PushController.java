package com.familyboard.controller;
import com.familyboard.model.PushSubscription;
import com.familyboard.repository.FamilyRepository;
import com.familyboard.repository.PushSubscriptionRepository;
import com.familyboard.service.PushNotificationService;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.*;

// Web push subscription endpoints. The frontend fetches the VAPID
// public key, subscribes via PushManager, and posts the subscription
// here keyed by family. Unsubscribe removes it by endpoint.
@RestController @RequestMapping("/api/push")
public class PushController {
  private final PushSubscriptionRepository subscriptions;
  private final FamilyRepository families;
  private final PushNotificationService push;

  public PushController(PushSubscriptionRepository subscriptions,
      FamilyRepository families, PushNotificationService push) {
    this.subscriptions = subscriptions;
    this.families = families;
    this.push = push;
  }

  @GetMapping("/public-key")
  public ResponseEntity<Map<String, String>> publicKey() {
    if (!push.isConfigured()) {
      return ResponseEntity.status(503)
          .body(Map.of("error", "Push notifications not configured"));
    }
    return ResponseEntity.ok(Map.of("publicKey", push.publicKey()));
  }

  // Body: {familyId, endpoint, keys:{p256dh, auth}}
  // (flat p256dh/auth also accepted). Upserts by endpoint so
  // re-enabling on the same phone never duplicates.
  @PostMapping("/subscribe")
  public ResponseEntity<Map<String, Object>> subscribe(@RequestBody Map<String, Object> body) {
    String familyIdText = str(body.get("familyId"));
    String endpoint = str(body.get("endpoint"));
    String p256dh = str(body.get("p256dh"));
    String auth = str(body.get("auth"));
    if (body.get("keys") instanceof Map<?, ?> keys) {
      if (p256dh == null) p256dh = str(keys.get("p256dh"));
      if (auth == null) auth = str(keys.get("auth"));
    }
    UUID familyId;
    try {
      familyId = UUID.fromString(familyIdText == null ? "" : familyIdText);
    } catch (Exception e) {
      return ResponseEntity.badRequest().body(Map.of("error", "Unknown family"));
    }
    if (endpoint == null || endpoint.isBlank()
        || p256dh == null || p256dh.isBlank()
        || auth == null || auth.isBlank()) {
      return ResponseEntity.badRequest().body(Map.of("error", "Missing subscription fields"));
    }
    if (families.findById(familyId).isEmpty()) {
      return ResponseEntity.badRequest().body(Map.of("error", "Unknown family"));
    }
    PushSubscription sub = subscriptions.findByEndpoint(endpoint)
        .orElseGet(PushSubscription::new);
    sub.familyId = familyId;
    sub.endpoint = endpoint;
    sub.p256dh = p256dh;
    sub.auth = auth;
    subscriptions.save(sub);
    return ResponseEntity.ok(Map.of("subscribed", true));
  }

  @PostMapping("/unsubscribe")
  @Transactional
  public Map<String, Object> unsubscribe(@RequestBody Map<String, Object> body) {
    String endpoint = str(body.get("endpoint"));
    if (endpoint != null && !endpoint.isBlank()) {
      subscriptions.deleteByEndpoint(endpoint);
    }
    return Map.of("subscribed", false);
  }

  private static String str(Object value) {
    return value == null ? null : String.valueOf(value);
  }
}
