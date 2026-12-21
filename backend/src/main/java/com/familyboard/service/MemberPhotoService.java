package com.familyboard.service;

import com.familyboard.dto.IntegrationDtos.MemberPhotoRemovedResponse;
import com.familyboard.dto.IntegrationDtos.MemberPhotoSavedResponse;
import com.familyboard.exception.ApiException;
import com.familyboard.model.MemberPhoto;
import com.familyboard.repository.MemberPhotoRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class MemberPhotoService {
  private final MemberPhotoRepository photos;
  private final FamilyService families;
  private final FamilyAccessService access;

  public MemberPhotoService(MemberPhotoRepository photos,
                            FamilyService families,
                            FamilyAccessService access) {
    this.photos = photos;
    this.families = families;
    this.access = access;
  }

  @Transactional(readOnly = true)
  public Map<String, String> list(UUID familyId) {
    access.require(familyId);
    families.requireFamily(familyId);
    Map<String, String> out = new LinkedHashMap<>();
    for (MemberPhoto photo : photos.findByFamilyId(familyId)) {
      out.put(photo.person, photo.photo);
    }
    return out;
  }

  public MemberPhotoSavedResponse put(UUID familyId, String person,
                                      String photo) {
    access.require(familyId);
    families.requireFamily(familyId);
    String member = requirePerson(person);
    if (photo == null || !photo.startsWith("data:image/jpeg;base64,")
        || photo.length() > 300_000) {
      throw ApiException.badRequest("Photo must be a small JPEG data URL");
    }
    MemberPhoto row = photos.findByFamilyIdAndPerson(familyId, member)
        .orElseGet(MemberPhoto::new);
    row.familyId = familyId;
    row.person = member;
    row.photo = photo;
    photos.save(row);
    return new MemberPhotoSavedResponse(member, "true");
  }

  public MemberPhotoRemovedResponse delete(
      UUID familyId, String person) {
    access.require(familyId);
    families.requireFamily(familyId);
    photos.deleteByFamilyIdAndPerson(familyId, requirePerson(person));
    return new MemberPhotoRemovedResponse("true");
  }

  private static String requirePerson(String person) {
    String member = person == null ? "" : person.trim();
    if (member.isEmpty() || member.length() > 50) {
      throw ApiException.badRequest("Bad person");
    }
    return member;
  }
}
