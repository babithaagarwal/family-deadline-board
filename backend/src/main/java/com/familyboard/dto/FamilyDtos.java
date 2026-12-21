package com.familyboard.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class FamilyDtos {
  private FamilyDtos() {}

  public record CreateFamilyRequest(
      @Size(max = 80) String name,
      @Email @Size(max = 254) String recoveryEmail,
      @NotEmpty(message = "Add at least one family member")
      @Size(max = 12) List<@NotBlank @Size(max = 40) String> members) {}

  public record GoogleConnectionSummary(
      UUID id,
      String memberName,
      String googleAccount,
      List<String> sources,
      Long lastSyncAtMillis,
      Integer lastGmailAdded,
      Integer lastCalendarAdded) {}

  public record FamilyResponse(
      UUID id,
      String name,
      String recoveryEmail,
      List<String> members,
      boolean googleConnected,
      List<String> googleConnectedSources,
      List<GoogleConnectionSummary> googleConnections,
      Long googleLastSyncAtMillis,
      Integer googleLastGmailAdded,
      Integer googleLastCalendarAdded) {}

  /** Returned only when establishing a session. */
  public record FamilySessionResponse(
      UUID id,
      String name,
      String inviteCode,
      String accessToken,
      String recoveryEmail,
      List<String> members,
      boolean googleConnected,
      List<String> googleConnectedSources,
      List<GoogleConnectionSummary> googleConnections,
      Long googleLastSyncAtMillis,
      Integer googleLastGmailAdded,
      Integer googleLastCalendarAdded) {}

  public record InviteCodeResponse(String inviteCode) {}

  public record RecoverFamilyCodeRequest(
      @Email @Size(max = 254) String email) {}

  public record MessageResponse(String message) {}

  public record UpdateMembersRequest(
      @NotEmpty(message = "Add at least one family member")
      @Size(max = 12) List<@NotBlank @Size(max = 40) String> members,
      Map<String, String> renames) {}

  public record UpdateRecoveryEmailRequest(
      @Email @Size(max = 254) String email) {}

  public record RenameFamilyRequest(
      @NotBlank(message = "Give the board a name")
      @Size(max = 80) String name) {}

  public record HomeHandoffResponse(String token, long expiresAtMillis) {}

  public record RedeemHomeHandoffRequest(
      @NotBlank(message = "Missing handoff token") String token) {}
}
