package com.familyboard.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class IntegrationDtos {
  private IntegrationDtos() {}

  public record MemberPhotoRequest(
      @NotBlank @Size(max = 300000) String photo) {}
  public record MemberPhotoSavedResponse(String person, String saved) {}
  public record MemberPhotoRemovedResponse(String removed) {}

  public record ExtractPhotoRequest(
      String imageBase64,
      String mimeType,
      String today,
      List<String> people,
      String mode) {}

  public record ExtractTextRequest(
      String text,
      String today,
      List<String> people) {}

  public record GoogleConnectLinkRequest(
      List<String> sources, String memberName) {}

  public record GoogleConnectLinkResponse(String url, long expiresAtMillis) {}

  public record GoogleSyncRequest(
      List<String> people,
      List<String> sources,
      String memberName,
      UUID connectionId) {}

  public record GoogleSourceCounts(
      int found, int kept, int skipped, Map<String, Integer> reasons) {}

  public record GoogleSyncResponse(
      List<Map<String, Object>> proposals,
      Map<String, GoogleSourceCounts> counts) {}

  public record GoogleSyncConnectionResultRequest(
      UUID connectionId, Integer gmailAdded, Integer calendarAdded) {}

  public record GoogleSyncResultRequest(
      Integer gmailAdded,
      Integer calendarAdded,
      List<GoogleSyncConnectionResultRequest> connections) {}

  public record GoogleSyncResultResponse(long googleLastSyncAtMillis) {}

  public record GoogleDisconnectRequest(UUID connectionId, String memberName) {}

  public record GoogleDisconnectResponse(
      boolean connected, List<String> disconnected) {}

  public record PushPublicKeyResponse(String publicKey) {}

  public record PushKeys(
      @Size(max = 512) String p256dh,
      @Size(max = 512) String auth) {}

  public record PushSubscribeRequest(
      UUID familyId,
      @Size(max = 2048) String endpoint,
      @Size(max = 512) String p256dh,
      @Size(max = 512) String auth,
      PushKeys keys) {}

  public record PushUnsubscribeRequest(@Size(max = 2048) String endpoint) {}
  public record PushSubscriptionResponse(boolean subscribed) {}

  public record FeedbackRequest(
      @Size(max = 2000) String message,
      @Size(max = 100) String name,
      @Email @Size(max = 254) String email) {}

  public record FeedbackResponse(boolean sent) {}
}
