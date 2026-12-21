package com.familyboard.mapper;

import com.familyboard.dto.FamilyDtos.FamilyResponse;
import com.familyboard.dto.FamilyDtos.FamilySessionResponse;
import com.familyboard.dto.FamilyDtos.GoogleConnectionSummary;
import com.familyboard.model.Family;
import java.util.List;

public final class FamilyMapper {
  private FamilyMapper() {}

  public static FamilyResponse toResponse(
      Family family, List<String> members,
      List<GoogleConnectionSummary> googleConnections,
      List<String> googleConnectedSources) {
    return new FamilyResponse(
        family.id, family.name, family.recoveryEmail,
        List.copyOf(members), !googleConnections.isEmpty(),
        List.copyOf(googleConnectedSources), List.copyOf(googleConnections),
        family.googleLastSyncAtMillis, family.googleLastGmailAdded,
        family.googleLastCalendarAdded);
  }

  public static FamilySessionResponse toSessionResponse(
      Family family, List<String> members,
      List<GoogleConnectionSummary> googleConnections,
      List<String> googleConnectedSources, String accessToken) {
    return new FamilySessionResponse(
        family.id, family.name, family.inviteCode, accessToken,
        family.recoveryEmail, List.copyOf(members),
        !googleConnections.isEmpty(), List.copyOf(googleConnectedSources),
        List.copyOf(googleConnections), family.googleLastSyncAtMillis,
        family.googleLastGmailAdded, family.googleLastCalendarAdded);
  }
}
