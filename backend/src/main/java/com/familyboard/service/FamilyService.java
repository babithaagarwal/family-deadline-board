package com.familyboard.service;

import com.familyboard.dto.FamilyDtos.CreateFamilyRequest;
import com.familyboard.dto.FamilyDtos.FamilyResponse;
import com.familyboard.dto.FamilyDtos.FamilySessionResponse;
import com.familyboard.dto.FamilyDtos.InviteCodeResponse;
import com.familyboard.dto.FamilyDtos.HomeHandoffResponse;
import com.familyboard.dto.FamilyDtos.MessageResponse;
import com.familyboard.dto.FamilyDtos.RenameFamilyRequest;
import com.familyboard.dto.FamilyDtos.UpdateMembersRequest;
import com.familyboard.dto.FamilyDtos.UpdateRecoveryEmailRequest;
import com.familyboard.exception.ApiException;
import com.familyboard.mapper.FamilyMapper;
import com.familyboard.model.BoardItem;
import com.familyboard.model.Family;
import com.familyboard.model.HomeHandoffToken;
import com.familyboard.model.MemberPhoto;
import com.familyboard.model.Routine;
import com.familyboard.repository.BoardItemRepository;
import com.familyboard.repository.FamilyRepository;
import com.familyboard.repository.HomeHandoffTokenRepository;
import com.familyboard.repository.MemberPhotoRepository;
import com.familyboard.repository.RoutineRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Family-board use cases. Controllers delegate here; this service owns
 * member migration/edit rules and talks to repositories. JPA entities
 * stay inside the service/repository layers and DTOs cross the API.
 */
@Service
@Transactional
public class FamilyService {
  private final FamilyRepository families;
  private final BoardItemRepository items;
  private final MemberPhotoRepository photos;
  private final RoutineRepository routines;
  private final HomeHandoffTokenRepository handoffs;
  private final RecoveryMailService recoveryMail;
  private final GoogleConnectionService googleConnections;
  private final FamilyAccessService access;
  private final String legacyBoardName;
  private final List<String> legacyMemberOrder;

  public FamilyService(
      FamilyRepository families,
      BoardItemRepository items,
      MemberPhotoRepository photos,
      RoutineRepository routines,
      HomeHandoffTokenRepository handoffs,
      RecoveryMailService recoveryMail,
      GoogleConnectionService googleConnections,
      FamilyAccessService access,
      @Value("${LEGACY_BOARD_NAME:}") String legacyBoardName,
      @Value("${LEGACY_MEMBER_ORDER:}") String legacyMemberOrder) {
    this.families = families;
    this.items = items;
    this.photos = photos;
    this.routines = routines;
    this.handoffs = handoffs;
    this.recoveryMail = recoveryMail;
    this.googleConnections = googleConnections;
    this.access = access;
    this.legacyBoardName = normalizeFamilyName(legacyBoardName);
    this.legacyMemberOrder = parseLegacyMemberOrder(legacyMemberOrder);
  }

  public FamilySessionResponse create(CreateFamilyRequest request) {
    List<String> members = normalizeMembers(request.members());
    if (members.isEmpty()) {
      throw ApiException.badRequest("Add at least one family member");
    }
    Family family = new Family();
    family.id = UUID.randomUUID();
    family.name = normalizeFamilyName(request.name());
    family.inviteCode =
        UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    family.recoveryEmail = normalizeEmail(request.recoveryEmail());
    family.membersRestored = Boolean.TRUE;
    family.applyMembers(members);
    Family saved = families.save(family);
    return toSessionResponse(saved, members);
  }

  public MessageResponse recover(String email) {
    String normalized = normalizeEmail(email);
    if (normalized != null) {
      families.findFirstByRecoveryEmailIgnoreCase(normalized)
          .ifPresent(recoveryMail::sendFamilyCode);
    }
    return new MessageResponse(
        "If that email is on file for a family board, we've emailed the family code to it.");
  }

  public FamilySessionResponse join(String code) {
    Family family = families.findByInviteCode(code.toUpperCase(Locale.ROOT))
        .orElseThrow(() -> ApiException.notFound("Unknown family code"));
    return toSessionResponse(resolveMembers(family));
  }

  public FamilyResponse get(UUID familyId) {
    access.require(familyId);
    return toResponse(resolveMembers(requireFamily(familyId)));
  }

  public InviteCodeResponse rotateInviteCode(
      UUID familyId) {
    access.require(familyId);
    Family family = requireFamily(familyId);
    String next;
    do {
      next = UUID.randomUUID().toString().substring(0, 8)
          .toUpperCase(Locale.ROOT);
    } while (next.equals(family.inviteCode)
        || families.findByInviteCode(next).isPresent());
    family.inviteCode = next;
    families.save(family);
    return new InviteCodeResponse(next);
  }

  public Family requireFamily(UUID familyId) {
    return families.findById(familyId)
        .orElseThrow(() -> ApiException.notFound("Unknown family"));
  }

  public FamilyResponse updateMembers(UUID familyId,
                                      UpdateMembersRequest request) {
    access.require(familyId);
    Family family = resolveMembers(requireFamily(familyId));
    List<String> current = family.members;
    List<String> next = normalizeMembers(request.members());
    if (next.isEmpty()) {
      throw ApiException.badRequest("Add at least one family member");
    }

    Map<String, String> renames = new LinkedHashMap<>();
    if (request.renames() != null) {
      request.renames().forEach((fromRaw, toRaw) -> {
        String from = fromRaw == null ? "" : fromRaw.trim();
        String to = toRaw == null ? "" : toRaw.trim();
        if (!from.isBlank() && next.contains(to) && !from.equals(to)) {
          renames.put(from, to);
        }
      });
    }
    Set<String> removed = new LinkedHashSet<>(current);
    removed.removeAll(next);
    removed.removeAll(renames.keySet());

    if (!renames.isEmpty() || !removed.isEmpty()) {
      for (BoardItem item : items.findByFamilyIdOrderByDateAscTimeAsc(familyId)) {
        String person = remap(item.person, renames, removed);
        String assigned = remapAssignees(item.assignedTo, renames, removed);
        if (!Objects.equals(person, item.person)
            || !Objects.equals(assigned, item.assignedTo)) {
          item.person = person;
          item.assignedTo = assigned;
          items.save(item);
        }
      }
      for (MemberPhoto photo : photos.findByFamilyId(familyId)) {
        if (removed.contains(photo.person)) {
          photos.delete(photo);
        } else if (renames.containsKey(photo.person)) {
          String to = renames.get(photo.person);
          if (photos.findByFamilyIdAndPerson(familyId, to).isPresent()) {
            photos.delete(photo);
          } else {
            photo.person = to;
            photos.save(photo);
          }
        }
      }
      for (Routine routine : routines.findByFamilyIdOrderByTimeAscTitleAsc(familyId)) {
        String person = remap(routine.person, renames, removed);
        if (!Objects.equals(person, routine.person)) {
          routine.person = person;
          routines.save(routine);
        }
      }
    }

    googleConnections.applyMemberEdits(family, renames, removed);
    family.membersRestored = Boolean.TRUE;
    List<String> ordered = creatorFirst(family, next);
    family.applyMembers(ordered);
    return toResponse(families.save(family), ordered);
  }

  public FamilyResponse updateRecoveryEmail(
      UUID familyId, UpdateRecoveryEmailRequest request) {
    access.require(familyId);
    Family family = requireFamily(familyId);
    family.recoveryEmail = normalizeEmail(request.email());
    return toResponse(resolveMembers(families.save(family)));
  }

  public FamilyResponse rename(UUID familyId, RenameFamilyRequest request) {
    access.require(familyId);
    String name = normalizeFamilyName(request.name());
    if (name == null) throw ApiException.badRequest("Give the board a name");
    Family family = requireFamily(familyId);
    family.name = name;
    return toResponse(resolveMembers(families.save(family)));
  }

  public HomeHandoffResponse createHomeHandoff(
      UUID familyId) {
    access.require(familyId);
    requireFamily(familyId);
    long now = System.currentTimeMillis();
    for (HomeHandoffToken old : handoffs.findByFamilyId(familyId)) {
      if (old.usedAtMillis != null || old.expiresAtMillis < now) {
        handoffs.delete(old);
      }
    }
    byte[] raw = new byte[32];
    new SecureRandom().nextBytes(raw);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    HomeHandoffToken row = new HomeHandoffToken();
    row.tokenHash = sha256Hex(token);
    row.familyId = familyId;
    row.expiresAtMillis = now + 7L * 24 * 60 * 60 * 1000;
    handoffs.save(row);
    return new HomeHandoffResponse(token, row.expiresAtMillis);
  }

  public FamilySessionResponse redeemHomeHandoff(String token) {
    if (token == null || token.isBlank()) {
      throw ApiException.badRequest("Missing handoff token");
    }
    HomeHandoffToken row = handoffs.findByTokenHash(sha256Hex(token.trim()))
        .orElse(null);
    long now = System.currentTimeMillis();
    if (row == null || row.usedAtMillis != null || row.expiresAtMillis < now) {
      throw ApiException.badRequest(
          "That link has expired — log in with your family code");
    }
    row.usedAtMillis = now;
    handoffs.save(row);
    return toSessionResponse(resolveMembers(requireFamily(row.familyId)));
  }

  private FamilyResponse toResponse(Family family) {
    return toResponse(family, family.members);
  }

  private FamilySessionResponse toSessionResponse(Family family) {
    return toSessionResponse(family, family.members);
  }

  private FamilySessionResponse toSessionResponse(
      Family family, List<String> members) {
    return FamilyMapper.toSessionResponse(
        family, members, googleConnections.summaries(family),
        googleConnections.connectedSources(family), access.issue(family.id));
  }

  private FamilyResponse toResponse(Family family, List<String> members) {
    return FamilyMapper.toResponse(
        family, members, googleConnections.summaries(family),
        googleConnections.connectedSources(family));
  }

  /**
   * Resolve and, when needed, persist members for boards created before
   * members were stored. A private deployment may configure one legacy
   * board name/member order through environment variables; no personal
   * names are compiled into the public source.
   */
  Family resolveMembers(Family family) {
    if (isLegacyBoard(family)
        && !Boolean.TRUE.equals(family.membersRestored)) {
      LinkedHashSet<String> restored = new LinkedHashSet<>(legacyMemberOrder);
      for (String name : family.storedMembers()) addName(restored, name);
      if (family.membersJson == null) {
        addDerivedNames(family, restored);
      }
      family.membersRestored = Boolean.TRUE;
      family.applyMembers(new ArrayList<>(restored));
      return families.save(family);
    }

    if (family.membersJson != null) {
      List<String> stored = family.storedMembers();
      List<String> ordered = creatorFirst(family, stored);
      if (!ordered.equals(stored)) {
        family.applyMembers(ordered);
        return families.save(family);
      }
      family.members = stored;
      return family;
    }

    LinkedHashSet<String> seen = new LinkedHashSet<>();
    addDerivedNames(family, seen);
    family.membersRestored = Boolean.TRUE;
    family.applyMembers(new ArrayList<>(seen));
    return families.save(family);
  }

  private void addDerivedNames(Family family, Set<String> names) {
    for (BoardItem item : items.findByFamilyIdOrderByDateAscTimeAsc(family.id)) {
      addName(names, item.person);
      if (item.assignedTo != null) {
        for (String name : item.assignedTo.split(",")) addName(names, name);
      }
    }
    for (MemberPhoto photo : photos.findByFamilyId(family.id)) {
      addName(names, "__family__".equals(photo.person) ? null : photo.person);
    }
  }

  private boolean isLegacyBoard(Family family) {
    return legacyBoardName != null && !legacyMemberOrder.isEmpty()
        && legacyBoardName.equalsIgnoreCase(normalizeFamilyName(family.name));
  }

  private List<String> creatorFirst(Family family, List<String> names) {
    if (!isLegacyBoard(family)) return names;
    List<String> ordered = new ArrayList<>();
    for (String legacy : legacyMemberOrder) {
      for (String name : names) {
        if (name.equalsIgnoreCase(legacy) && !ordered.contains(name)) {
          ordered.add(name);
        }
      }
    }
    for (String name : names) {
      if (!ordered.contains(name)) ordered.add(name);
    }
    return ordered;
  }

  private static List<String> parseLegacyMemberOrder(String raw) {
    if (raw == null || raw.isBlank()) return List.of();
    return normalizeMembers(List.of(raw.split(",")));
  }

  private static void addName(Set<String> seen, String name) {
    if (name == null) return;
    String trimmed = name.trim();
    if (trimmed.isBlank() || trimmed.equalsIgnoreCase("Everyone")) return;
    for (String existing : seen) {
      if (existing.equalsIgnoreCase(trimmed)) return;
    }
    seen.add(trimmed);
  }

  static List<String> normalizeMembers(List<?> raw) {
    List<String> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    if (raw != null) {
      for (Object entry : raw) {
        if (entry == null) continue;
        String name = String.valueOf(entry).replace(",", " ").trim()
            .replaceAll("\\s+", " ");
        if (name.isBlank() || name.equalsIgnoreCase("Everyone")) continue;
        if (name.length() > 40) name = name.substring(0, 40).trim();
        if (seen.add(name.toLowerCase(Locale.ROOT))) out.add(name);
        if (out.size() >= 12) break;
      }
    }
    return out;
  }

  static String normalizeFamilyName(Object raw) {
    if (raw == null) return null;
    String name = String.valueOf(raw).trim().replaceAll("\\s+", " ");
    if (name.isBlank()) return null;
    return name.length() > 80 ? name.substring(0, 80).trim() : name;
  }

  private static String normalizeEmail(String email) {
    if (email == null || email.isBlank()) return null;
    return email.trim().toLowerCase(Locale.ROOT);
  }

  private static String remapAssignees(
      String raw, Map<String, String> renames, Set<String> removed) {
    if (raw == null || raw.isBlank()) return raw;
    LinkedHashSet<String> names = new LinkedHashSet<>();
    for (String part : raw.split(",")) {
      String name = part.trim();
      if (name.isBlank() || name.equals("Everyone")) continue;
      if (renames.containsKey(name)) names.add(renames.get(name));
      else if (!removed.contains(name)) names.add(name);
    }
    return names.isEmpty() ? "Everyone" : String.join(",", names);
  }

  private static String remap(
      String name, Map<String, String> renames, Set<String> removed) {
    if (name == null || name.isBlank() || name.equals("Everyone")) return name;
    if (renames.containsKey(name)) return renames.get(name);
    if (removed.contains(name)) return "Everyone";
    return name;
  }

  static String sha256Hex(String value) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(value.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder();
      for (byte b : digest) hex.append(String.format("%02x", b));
      return hex.toString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
