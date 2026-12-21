package com.familyboard.service;

import com.familyboard.dto.IntegrationDtos.PushPublicKeyResponse;
import com.familyboard.dto.IntegrationDtos.PushSubscribeRequest;
import com.familyboard.dto.IntegrationDtos.PushSubscriptionResponse;
import com.familyboard.exception.ApiException;
import com.familyboard.model.PushSubscription;
import com.familyboard.repository.PushSubscriptionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PushSubscriptionService {
  private final PushSubscriptionRepository subscriptions;
  private final FamilyService families;
  private final PushNotificationService push;
  private final FamilyAccessService access;

  public PushSubscriptionService(PushSubscriptionRepository subscriptions,
                                 FamilyService families,
                                 PushNotificationService push,
                                 FamilyAccessService access) {
    this.subscriptions = subscriptions;
    this.families = families;
    this.push = push;
    this.access = access;
  }

  @Transactional(readOnly = true)
  public PushPublicKeyResponse publicKey() {
    access.requireAny();
    if (!push.isConfigured()) {
      throw ApiException.serviceUnavailable(
          "Push notifications not configured");
    }
    return new PushPublicKeyResponse(push.publicKey());
  }

  public PushSubscriptionResponse subscribe(PushSubscribeRequest request) {
    if (request == null || request.familyId() == null) {
      throw ApiException.badRequest("Unknown family");
    }
    String endpoint = trimToNull(request.endpoint());
    String p256dh = trimToNull(request.p256dh());
    String auth = trimToNull(request.auth());
    if (request.keys() != null) {
      if (p256dh == null) p256dh = trimToNull(request.keys().p256dh());
      if (auth == null) auth = trimToNull(request.keys().auth());
    }
    if (endpoint == null || p256dh == null || auth == null) {
      throw ApiException.badRequest("Missing subscription fields");
    }
    access.require(request.familyId());
    try {
      families.requireFamily(request.familyId());
    } catch (ApiException e) {
      throw ApiException.badRequest("Unknown family");
    }
    PushSubscription subscription = subscriptions.findByEndpoint(endpoint)
        .orElseGet(PushSubscription::new);
    subscription.familyId = request.familyId();
    subscription.endpoint = endpoint;
    subscription.p256dh = p256dh;
    subscription.auth = auth;
    subscriptions.save(subscription);
    return new PushSubscriptionResponse(true);
  }

  public PushSubscriptionResponse unsubscribe(String endpoint) {
    var authenticatedFamilyId = access.requireAny();
    String value = trimToNull(endpoint);
    if (value != null) {
      subscriptions.findByEndpoint(value)
          .filter(row -> row.familyId.equals(authenticatedFamilyId))
          .ifPresent(subscriptions::delete);
    }
    return new PushSubscriptionResponse(false);
  }

  private static String trimToNull(String value) {
    if (value == null || value.isBlank()) return null;
    return value.trim();
  }
}
