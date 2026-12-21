package com.familyboard.controller;

import com.familyboard.dto.IntegrationDtos.GoogleConnectLinkRequest;
import com.familyboard.dto.IntegrationDtos.GoogleConnectLinkResponse;
import com.familyboard.dto.IntegrationDtos.GoogleDisconnectRequest;
import com.familyboard.dto.IntegrationDtos.GoogleDisconnectResponse;
import com.familyboard.dto.IntegrationDtos.GoogleSyncRequest;
import com.familyboard.dto.IntegrationDtos.GoogleSyncResponse;
import com.familyboard.dto.IntegrationDtos.GoogleSyncResultRequest;
import com.familyboard.dto.IntegrationDtos.GoogleSyncResultResponse;
import com.familyboard.service.GoogleSyncService;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapter only; OAuth and sync rules live in GoogleSyncService. */
@RestController
@RequestMapping("/api")
public class GoogleSyncController {
  private final GoogleSyncService googleSync;

  public GoogleSyncController(GoogleSyncService googleSync) {
    this.googleSync = googleSync;
  }

  @PostMapping("/families/{familyId}/google/connect-link")
  public GoogleConnectLinkResponse createConnectLink(
      @PathVariable UUID familyId,
      @RequestBody GoogleConnectLinkRequest request) {
    return googleSync.createConnectLink(familyId, request);
  }

  @GetMapping("/google/connect")
  public ResponseEntity<Void> connect(@RequestParam String token) {
    return redirect(googleSync.connectUrl(token));
  }

  @GetMapping("/google/callback")
  public ResponseEntity<Void> callback(
      @RequestParam(required = false) String code,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String error) {
    return redirect(googleSync.callbackRedirect(code, state, error));
  }

  @PostMapping("/families/{familyId}/google/sync")
  public GoogleSyncResponse sync(
      @PathVariable UUID familyId,
      @RequestBody(required = false) GoogleSyncRequest request) {
    return googleSync.sync(familyId, request);
  }

  @PostMapping("/families/{familyId}/google/sync-result")
  public GoogleSyncResultResponse syncResult(
      @PathVariable UUID familyId,
      @RequestBody(required = false) GoogleSyncResultRequest request) {
    return googleSync.syncResult(familyId, request);
  }

  @PostMapping("/families/{familyId}/google/disconnect")
  public GoogleDisconnectResponse disconnect(
      @PathVariable UUID familyId,
      @RequestBody(required = false) GoogleDisconnectRequest request) {
    return googleSync.disconnect(familyId, request);
  }

  private static ResponseEntity<Void> redirect(String location) {
    return ResponseEntity.status(HttpStatus.FOUND)
        .header(HttpHeaders.LOCATION, URI.create(location).toString())
        .build();
  }
}
