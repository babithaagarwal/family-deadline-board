package com.familyboard.controller;

import com.familyboard.dto.FamilyDtos.CreateFamilyRequest;
import com.familyboard.dto.FamilyDtos.FamilyResponse;
import com.familyboard.dto.FamilyDtos.FamilySessionResponse;
import com.familyboard.dto.FamilyDtos.InviteCodeResponse;
import com.familyboard.dto.FamilyDtos.HomeHandoffResponse;
import com.familyboard.dto.FamilyDtos.MessageResponse;
import com.familyboard.dto.FamilyDtos.RecoverFamilyCodeRequest;
import com.familyboard.dto.FamilyDtos.RedeemHomeHandoffRequest;
import com.familyboard.dto.FamilyDtos.RenameFamilyRequest;
import com.familyboard.dto.FamilyDtos.UpdateMembersRequest;
import com.familyboard.dto.FamilyDtos.UpdateRecoveryEmailRequest;
import com.familyboard.service.FamilyService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapter only; family rules live in FamilyService. */
@RestController
@RequestMapping("/api")
public class FamilyController {
  private final FamilyService families;

  public FamilyController(FamilyService families) {
    this.families = families;
  }

  @PostMapping("/families")
  public ResponseEntity<FamilySessionResponse> create(
      @Valid @RequestBody CreateFamilyRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(families.create(request));
  }

  @PostMapping("/families/recover")
  public MessageResponse recover(
      @Valid @RequestBody RecoverFamilyCodeRequest request) {
    return families.recover(request == null ? null : request.email());
  }

  @GetMapping("/families/join/{code}")
  public FamilySessionResponse join(@PathVariable String code) {
    return families.join(code);
  }

  @GetMapping("/families/{familyId}")
  public FamilyResponse get(@PathVariable UUID familyId) {
    return families.get(familyId);
  }

  @PostMapping("/families/{familyId}/invite-code/rotate")
  public InviteCodeResponse rotateInviteCode(
      @PathVariable UUID familyId) {
    return families.rotateInviteCode(familyId);
  }

  @PatchMapping("/families/{familyId}/members")
  public FamilyResponse updateMembers(
      @PathVariable UUID familyId,
      @Valid @RequestBody UpdateMembersRequest request) {
    return families.updateMembers(familyId, request);
  }

  @PatchMapping("/families/{familyId}/recovery-email")
  public FamilyResponse updateRecoveryEmail(
      @PathVariable UUID familyId,
      @Valid @RequestBody UpdateRecoveryEmailRequest request) {
    return families.updateRecoveryEmail(familyId, request);
  }

  @PatchMapping("/families/{familyId}")
  public FamilyResponse rename(
      @PathVariable UUID familyId,
      @Valid @RequestBody RenameFamilyRequest request) {
    return families.rename(familyId, request);
  }

  @PostMapping("/families/{familyId}/home-handoff")
  public HomeHandoffResponse createHomeHandoff(
      @PathVariable UUID familyId) {
    return families.createHomeHandoff(familyId);
  }

  @PostMapping("/home-handoff/redeem")
  public FamilySessionResponse redeemHomeHandoff(
      @Valid @RequestBody RedeemHomeHandoffRequest request) {
    return families.redeemHomeHandoff(request.token());
  }
}
