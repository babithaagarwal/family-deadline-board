package com.familyboard.controller;
import com.familyboard.model.MemberPhoto;
import com.familyboard.repository.FamilyRepository;
import com.familyboard.repository.MemberPhotoRepository;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

// Family member avatar photos: one small JPEG data URL per person,
// shared across the family's phones like the board items.
@RestController @RequestMapping("/api/families/{familyId}/photos")
public class MemberPhotoController {
  private final MemberPhotoRepository photos;
  private final FamilyRepository families;
  public MemberPhotoController(MemberPhotoRepository p, FamilyRepository f) {
    photos = p; families = f;
  }

  private void requireFamily(UUID familyId) {
    if (!families.existsById(familyId)) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown family");
    }
  }
  private static String requirePerson(String person) {
    String p = person == null ? "" : person.trim();
    if (p.isEmpty() || p.length() > 50) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bad person");
    }
    return p;
  }

  // All photos for the board: { "Babitha": "data:image/jpeg;base64,…", … }
  @GetMapping public Map<String, String> list(@PathVariable UUID familyId) {
    requireFamily(familyId);
    Map<String, String> out = new LinkedHashMap<>();
    for (MemberPhoto mp : photos.findByFamilyId(familyId)) out.put(mp.person, mp.photo);
    return out;
  }

  @PutMapping("/{person}") public Map<String, String> put(
      @PathVariable UUID familyId, @PathVariable String person,
      @RequestBody Map<String, String> body) {
    requireFamily(familyId);
    String p = requirePerson(person);
    String photo = body.get("photo");
    if (photo == null || !photo.startsWith("data:image/jpeg;base64,")
        || photo.length() > 300_000) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
          "Photo must be a small JPEG data URL");
    }
    MemberPhoto mp = photos.findByFamilyIdAndPerson(familyId, p)
        .orElseGet(MemberPhoto::new);
    mp.familyId = familyId; mp.person = p; mp.photo = photo;
    photos.save(mp);
    return Map.of("person", p, "saved", "true");
  }

  @Transactional
  @DeleteMapping("/{person}") public Map<String, String> delete(
      @PathVariable UUID familyId, @PathVariable String person) {
    requireFamily(familyId);
    photos.deleteByFamilyIdAndPerson(familyId, requirePerson(person));
    return Map.of("removed", "true");
  }
}
