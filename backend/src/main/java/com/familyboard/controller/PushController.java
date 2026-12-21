package com.familyboard.controller;

import com.familyboard.dto.IntegrationDtos.PushPublicKeyResponse;
import com.familyboard.dto.IntegrationDtos.PushSubscribeRequest;
import com.familyboard.dto.IntegrationDtos.PushSubscriptionResponse;
import com.familyboard.dto.IntegrationDtos.PushUnsubscribeRequest;
import com.familyboard.service.PushSubscriptionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapter only; subscription rules live in the service layer. */
@RestController
@RequestMapping("/api/push")
public class PushController {
  private final PushSubscriptionService subscriptions;

  public PushController(PushSubscriptionService subscriptions) {
    this.subscriptions = subscriptions;
  }

  @GetMapping("/public-key")
  public PushPublicKeyResponse publicKey() {
    return subscriptions.publicKey();
  }

  @PostMapping("/subscribe")
  public PushSubscriptionResponse subscribe(
      @Valid @RequestBody PushSubscribeRequest request) {
    return subscriptions.subscribe(request);
  }

  @PostMapping("/unsubscribe")
  public PushSubscriptionResponse unsubscribe(
      @Valid @RequestBody PushUnsubscribeRequest request) {
    return subscriptions.unsubscribe(request == null ? null : request.endpoint());
  }
}
