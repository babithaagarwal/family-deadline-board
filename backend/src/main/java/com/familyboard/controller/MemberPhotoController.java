package com.familyboard.controller;

import com.familyboard.dto.IntegrationDtos.MemberPhotoRemovedResponse;
import com.familyboard.dto.IntegrationDtos.MemberPhotoRequest;
import com.familyboard.dto.IntegrationDtos.MemberPhotoSavedResponse;
import com.familyboard.service.MemberPhotoService;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapter only; photo rules live in MemberPhotoService. */
@RestController
@RequestMapping("/api/families/{familyId}/photos")
public class MemberPhotoController {
  private final MemberPhotoService photos;

  public MemberPhotoController(MemberPhotoService photos) {
    this.photos = photos;
  }

  @GetMapping
  public Map<String, String> list(@PathVariable UUID familyId) {
    return photos.list(familyId);
  }

  @PutMapping("/{person}")
  public MemberPhotoSavedResponse put(
      @PathVariable UUID familyId, @PathVariable String person,
      @Valid @RequestBody MemberPhotoRequest request) {
    return photos.put(familyId, person, request.photo());
  }

  @DeleteMapping("/{person}")
  public MemberPhotoRemovedResponse delete(
      @PathVariable UUID familyId, @PathVariable String person) {
    return photos.delete(familyId, person);
  }
}
