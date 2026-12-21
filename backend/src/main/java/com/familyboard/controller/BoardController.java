package com.familyboard.controller;
import com.familyboard.model.*;
import com.familyboard.repository.*;
import com.familyboard.service.GoogleConnectionService;
import com.familyboard.service.RecoveryMailService;
import com.familyboard.service.ReminderService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
@RestController @RequestMapping("/api")
public class BoardController {
  private final BoardItemRepository items; private final FamilyRepository families;
  private final MemberPhotoRepository photos;
  private final RoutineRepository routines;
  private final RecoveryMailService recoveryMail;
  private final ReminderService reminders;
  private final GoogleConnectionService googleConnections;
  private final HomeHandoffTokenRepository handoffs;
  // Order only for migrating pre-members boards: names already in use on
  // such a board keep their familiar order; any other names follow in
  // first-seen order. New families never get these names.
  private static final List<String> LEGACY_ORDER =
      List.of("Babitha", "Suresh", "Aarushi", "Ishita");
  public BoardController(BoardItemRepository i, FamilyRepository f,
      MemberPhotoRepository ph, RoutineRepository rt,
      RecoveryMailService r, ReminderService rem,
      GoogleConnectionService gc, HomeHandoffTokenRepository h){
    items=i;families=f;photos=ph;routines=rt;recoveryMail=r;reminders=rem;
    googleConnections=gc;handoffs=h;
  }
  @PostMapping("/families") public ResponseEntity<?> createFamily(@RequestBody Family fam){
    List<String> members = normalizeMembers(fam.members);
    if (members.isEmpty()) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
          .body(Map.of("error", "Add at least one family member"));
    }
    fam.id = UUID.randomUUID();
    fam.inviteCode = UUID.randomUUID().toString().substring(0,8).toUpperCase();
    fam.recoveryEmail = normalizeEmail(fam.recoveryEmail);
    fam.googleRefreshToken = null;
    fam.googleSources = null;
    fam.googleLastSyncAtMillis = null;
    fam.googleLastGmailAdded = null;
    fam.googleLastCalendarAdded = null;
    fam.membersRestored = Boolean.TRUE; // members asked at create; no repair
    fam.applyMembers(members);
    return ResponseEntity.ok(googleConnections.populate(families.save(fam)));
  }
  // Email the family code to the recovery address on file. Always returns
  // the same generic message so callers cannot probe which emails exist.
  @PostMapping("/families/recover") public Map<String,String> recover(@RequestBody Map<String,String> body){
    String email = normalizeEmail(body.get("email"));
    if (email != null) {
      families.findFirstByRecoveryEmailIgnoreCase(email)
          .ifPresent(recoveryMail::sendFamilyCode);
    }
    return Map.of("message",
        "If that email is on file for a family board, we've emailed the family code to it.");
  }
  private static String normalizeEmail(String email){
    if (email == null || email.isBlank()) return null;
    return email.trim().toLowerCase();
  }

  // Home Screen handoff: a logged-in browser mints a one-time token
  // and puts it in the page URL before Add to Home Screen, because
  // iOS gives the installed app separate storage and it would
  // otherwise ask for the family code again. The installed app
  // redeems the token once and lands straight on the board.
  // Only the token hash is stored; tokens expire in 7 days.
  @PostMapping("/families/{familyId}/home-handoff")
  public ResponseEntity<?> createHomeHandoff(@PathVariable UUID familyId){
    families.findById(familyId).orElseThrow();
    long now = System.currentTimeMillis();
    // Clean this family's spent/expired tokens while we are here.
    for (HomeHandoffToken old : handoffs.findByFamilyId(familyId)) {
      if (old.usedAtMillis != null || old.expiresAtMillis < now) {
        handoffs.delete(old);
      }
    }
    byte[] raw = new byte[32];
    new SecureRandom().nextBytes(raw);
    String token = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(raw);
    HomeHandoffToken row = new HomeHandoffToken();
    row.tokenHash = sha256Hex(token);
    row.familyId = familyId;
    row.expiresAtMillis = now + 7L * 24 * 60 * 60 * 1000;
    handoffs.save(row);
    return ResponseEntity.ok(Map.of(
        "token", token, "expiresAtMillis", row.expiresAtMillis));
  }
  @PostMapping("/home-handoff/redeem")
  public ResponseEntity<?> redeemHomeHandoff(
      @RequestBody Map<String,String> body){
    String token = body == null ? null : body.get("token");
    if (token == null || token.isBlank()) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
          .body(Map.of("error", "Missing handoff token"));
    }
    HomeHandoffToken row = handoffs.findByTokenHash(sha256Hex(token.trim()))
        .orElse(null);
    long now = System.currentTimeMillis();
    if (row == null || row.usedAtMillis != null
        || row.expiresAtMillis < now) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(
          "error", "That link has expired — log in with your family code"));
    }
    row.usedAtMillis = now;
    handoffs.save(row);
    Family fam = families.findById(row.familyId).orElseThrow();
    return ResponseEntity.ok(withMembers(fam));
  }
  static String sha256Hex(String value){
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
  @GetMapping("/families/join/{code}") public Family join(@PathVariable String code){
    return withMembers(families.findByInviteCode(code.toUpperCase()).orElseThrow());
  }
  @GetMapping("/families/{familyId}") public Family getFamily(@PathVariable UUID familyId){
    return withMembers(families.findById(familyId).orElseThrow());
  }
  // Edit members (Menu): add / remove / rename. Body:
  // {members: [names], renames: {oldName: newName}}.
  // Renames carry over to items + photos; removed members' items fall
  // back to Everyone and their photo is deleted.
  @PatchMapping("/families/{familyId}/members") public ResponseEntity<?> setMembers(
      @PathVariable UUID familyId, @RequestBody Map<String,Object> body){
    Family fam = withMembers(families.findById(familyId).orElseThrow());
    List<String> next = normalizeMembers(body.get("members"));
    if (next.isEmpty()) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
          .body(Map.of("error", "Add at least one family member"));
    }
    Map<String,String> renames = new LinkedHashMap<>();
    if (body.get("renames") instanceof Map<?,?> raw) {
      raw.forEach((k, v) -> {
        String from = k == null ? "" : String.valueOf(k).trim();
        String to = v == null ? "" : String.valueOf(v).trim();
        if (!from.isBlank() && next.contains(to) && !from.equals(to)) {
          renames.put(from, to);
        }
      });
    }
    Set<String> removed = new LinkedHashSet<>(fam.members);
    removed.removeAll(next);
    removed.removeAll(renames.keySet());
    if (!renames.isEmpty() || !removed.isEmpty()) {
      for (BoardItem item : items.findByFamilyIdOrderByDateAscTimeAsc(familyId)) {
        String person = remap(item.person, renames, removed);
        String assigned = remapAssignees(item.assignedTo, renames, removed);
        if (!Objects.equals(person, item.person)
            || !Objects.equals(assigned, item.assignedTo)) {
          item.person = person; item.assignedTo = assigned;
          items.save(item);
        }
      }
      for (MemberPhoto photo : photos.findByFamilyId(familyId)) {
        if (removed.contains(photo.person)) {
          photos.delete(photo);
        } else if (renames.containsKey(photo.person)) {
          String to = renames.get(photo.person);
          if (photos.findByFamilyIdAndPerson(familyId, to).isPresent()) {
            photos.delete(photo); // target already has a photo; keep it
          } else {
            photo.person = to; photos.save(photo);
          }
        }
      }
      for (Routine routine : routines.findByFamilyIdOrderByTimeAscTitleAsc(familyId)) {
        String person = remap(routine.person, renames, removed);
        if (!Objects.equals(person, routine.person)) {
          routine.person = person; routines.save(routine);
        }
      }
    }
    // Google connections follow their member: rename carries over,
    // removal disconnects that member only.
    googleConnections.applyMemberEdits(fam, renames, removed);
    fam.membersRestored = Boolean.TRUE; // explicit Menu edit always sticks
    fam.applyMembers(creatorFirst(fam, next));
    return ResponseEntity.ok(googleConnections.populate(families.save(fam)));
  }
  // assignedTo is a comma-separated member list ("Everyone" exclusive);
  // single-name values from older items parse as a one-person list.
  static String normalizeAssignees(String raw){
    LinkedHashSet<String> names = new LinkedHashSet<>();
    if (raw != null) for (String part : raw.split(",")) {
      String name = part.trim().replaceAll("\\s+", " ");
      if (name.equalsIgnoreCase("Everyone")) return "Everyone";
      if (!name.isBlank()) names.add(name.length() > 40 ? name.substring(0, 40).trim() : name);
      if (names.size() >= 12) break;
    }
    return names.isEmpty() ? "Everyone" : String.join(",", names);
  }
  private static String remapAssignees(String raw, Map<String,String> renames, Set<String> removed){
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
  private static String remap(String name, Map<String,String> renames, Set<String> removed){
    if (name == null || name.isBlank() || name.equals("Everyone")) return name;
    if (renames.containsKey(name)) return renames.get(name);
    if (removed.contains(name)) return "Everyone";
    return name;
  }
  // Populate fam.members for the response. Boards created before members
  // were stored (membersJson null) migrate once: names are derived from
  // their existing items (person/assignedTo) and member photos, then
  // persisted — and a brand-new/empty legacy board simply has none until
  // added in Menu. New families always set members at create.
  // Exception: the original "Agarwal Pariwar" board predates stored
  // members and its items only named Aarushi, so derivation lost
  // Babitha/Suresh/Ishita. Restore its four members once (extras kept
  // after them); membersRestored then makes later Menu edits stick.
  private Family withMembers(Family fam){
    return googleConnections.populate(withMembersOnly(fam));
  }
  private Family withMembersOnly(Family fam){
    boolean agarwalPariwar = fam.name != null
        && fam.name.trim().replaceAll("\\s+", " ")
            .equalsIgnoreCase("Agarwal Pariwar");
    if (agarwalPariwar && !Boolean.TRUE.equals(fam.membersRestored)) {
      LinkedHashSet<String> restored = new LinkedHashSet<>(LEGACY_ORDER);
      for (String name : fam.storedMembers()) addName(restored, name);
      if (fam.membersJson == null) {
        for (BoardItem item : items.findByFamilyIdOrderByDateAscTimeAsc(fam.id)) {
          addName(restored, item.person);
          if (item.assignedTo != null)
            for (String name : item.assignedTo.split(",")) addName(restored, name);
        }
        for (MemberPhoto photo : photos.findByFamilyId(fam.id))
          addName(restored, "__family__".equals(photo.person) ? null : photo.person);
      }
      fam.membersRestored = Boolean.TRUE;
      fam.applyMembers(new ArrayList<>(restored));
      return families.save(fam);
    }
    if (fam.membersJson != null) {
      List<String> stored = fam.storedMembers();
      List<String> ordered = creatorFirst(fam, stored);
      if (!ordered.equals(stored)) {
        // Persist creator-first order so every phone agrees.
        fam.applyMembers(ordered);
        return families.save(fam);
      }
      fam.members = stored;
      return fam;
    }
    LinkedHashSet<String> seen = new LinkedHashSet<>();
    for (BoardItem item : items.findByFamilyIdOrderByDateAscTimeAsc(fam.id)) {
      addName(seen, item.person);
      if (item.assignedTo != null)
        for (String name : item.assignedTo.split(",")) addName(seen, name);
    }
    for (MemberPhoto photo : photos.findByFamilyId(fam.id)) addName(seen, "__family__".equals(photo.person) ? null : photo.person);
    List<String> derived = new ArrayList<>();
    for (String legacy : LEGACY_ORDER) if (seen.remove(legacy)) derived.add(legacy);
    derived.addAll(seen);
    fam.membersRestored = Boolean.TRUE;
    fam.applyMembers(derived);
    return families.save(fam);
  }
  // Creator first: on the original Agarwal Pariwar board (created by
  // Babitha) the stored order put Aarushi first, from the pre-members
  // migration / manual Menu adds. Reorder only names already present —
  // Babitha, Suresh, Aarushi, Ishita, then extras in stored order — so
  // intentional removals/renames still stick and nothing is re-added.
  // Other boards keep create order (first name entered = creator).
  private static List<String> creatorFirst(Family fam, List<String> names){
    boolean agarwalPariwar = fam.name != null
        && fam.name.trim().replaceAll("\\s+", " ")
            .equalsIgnoreCase("Agarwal Pariwar");
    if (!agarwalPariwar) return names;
    List<String> ordered = new ArrayList<>();
    for (String legacy : LEGACY_ORDER)
      for (String name : names)
        if (name.equalsIgnoreCase(legacy) && !ordered.contains(name))
          ordered.add(name);
    for (String name : names) if (!ordered.contains(name)) ordered.add(name);
    return ordered;
  }
  private static void addName(Set<String> seen, String name){
    if (name == null) return;
    String trimmed = name.trim();
    if (trimmed.isBlank() || trimmed.equalsIgnoreCase("Everyone")) return;
    for (String existing : seen)
      if (existing.equalsIgnoreCase(trimmed)) return;
    seen.add(trimmed);
  }
  // Trim, cap length/count, drop blanks + "Everyone" (reserved), dedupe
  // case-insensitively keeping first spelling.
  static List<String> normalizeMembers(Object raw){
    List<String> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    if (raw instanceof List<?> list) {
      for (Object entry : list) {
        if (entry == null) continue;
        String name = String.valueOf(entry).replace(",", " ").trim().replaceAll("\\s+", " ");
        if (name.isBlank() || name.equalsIgnoreCase("Everyone")) continue;
        if (name.length() > 40) name = name.substring(0, 40).trim();
        if (seen.add(name.toLowerCase(Locale.ROOT))) out.add(name);
        if (out.size() >= 12) break;
      }
    }
    return out;
  }
  // Attach (or update) the recovery email on an existing board, e.g. one
  // created before email recovery existed. Blank clears it.
  @PatchMapping("/families/{familyId}/recovery-email") public Family setRecoveryEmail(
      @PathVariable UUID familyId, @RequestBody Map<String,String> body){
    Family fam = families.findById(familyId).orElseThrow();
    fam.recoveryEmail = normalizeEmail(body.get("email"));
    return withMembers(families.save(fam));
  }
  // Edit the board / family name (Menu). Members, code and items stay.
  @PatchMapping("/families/{familyId}") public ResponseEntity<?> renameFamily(
      @PathVariable UUID familyId, @RequestBody Map<String,Object> body){
    String name = normalizeFamilyName(body.get("name"));
    if (name == null) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
          .body(Map.of("error", "Give the board a name"));
    }
    Family fam = families.findById(familyId).orElseThrow();
    fam.name = name;
    return ResponseEntity.ok(withMembers(families.save(fam)));
  }
  static String normalizeFamilyName(Object raw){
    if (raw == null) return null;
    String name = String.valueOf(raw).trim().replaceAll("\\s+", " ");
    if (name.isBlank()) return null;
    return name.length() > 80 ? name.substring(0,80).trim() : name;
  }
  @GetMapping("/families/{familyId}/items") public List<BoardItem> list(@PathVariable UUID familyId){
    reminders.cleanupPastClutter(familyId);
    return items.findByFamilyIdOrderByDateAscTimeAsc(familyId);
  }
  @PostMapping("/families/{familyId}/items") public BoardItem add(@PathVariable UUID familyId,@RequestBody BoardItem item){
    item.familyId=familyId; item.assignedTo=normalizeAssignees(item.assignedTo);
    item.doneAt = item.done ? Instant.now() : null;
    return items.save(item);
  }
  // Full edit for a board or shopping item (title, person, category,
  // date/time, place, amount, action, hosts, assignees). Keys absent
  // from the body keep their value; explicit null/blank clears the
  // optional fields, so a shopping item can drop its date. Done state,
  // source and family never change here. Moving date/time re-arms the
  // reminders so the new time gets its day-before + 30-min nudges.
  @PatchMapping("/items/{id}") public ResponseEntity<?> update(
      @PathVariable UUID id, @RequestBody Map<String,Object> body){
    BoardItem item = items.findById(id).orElseThrow();
    String error = applyItemEdit(item, body);
    if (error != null) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
          .body(Map.of("error", error));
    }
    return ResponseEntity.ok(items.save(item));
  }
  static final Set<String> CATEGORIES = Set.of(
      "school","appointment","bill","coupon","signup","event","shopping","other");
  static String applyItemEdit(BoardItem item, Map<String,Object> body){
    if (body.containsKey("title")) {
      String title = clean(body.get("title"), 512);
      if (title == null) return "Give it a title";
      item.title = title;
    }
    if (body.containsKey("person")) {
      String person = clean(body.get("person"), 40);
      item.person = person == null ? "Everyone" : person;
    }
    if (body.containsKey("hosts")) item.hosts = clean(body.get("hosts"), 512);
    if (body.containsKey("category")) {
      String category = clean(body.get("category"), 40);
      item.category = category != null
          && CATEGORIES.contains(category.toLowerCase(Locale.ROOT))
          ? category.toLowerCase(Locale.ROOT) : "other";
    }
    boolean whenChanged = false;
    if (body.containsKey("date")) {
      String raw = clean(body.get("date"), 10);
      LocalDate date = null;
      if (raw != null) {
        try { date = LocalDate.parse(raw); }
        catch (Exception e) { return "Pick a valid date"; }
      }
      if (date == null && !"shopping".equals(item.category)) {
        return "Pick a date";
      }
      whenChanged |= !Objects.equals(date, item.date);
      item.date = date;
    }
    if (body.containsKey("time")) {
      String raw = clean(body.get("time"), 8);
      LocalTime time = null;
      if (raw != null) {
        try { time = LocalTime.parse(raw.length() == 5 ? raw + ":00" : raw); }
        catch (Exception e) { return "Pick a valid time"; }
      }
      whenChanged |= !Objects.equals(time, item.time);
      item.time = time;
    }
    if (body.containsKey("location")) item.location = clean(body.get("location"), 255);
    if (body.containsKey("amount")) item.amount = clean(body.get("amount"), 255);
    if (body.containsKey("actionNeeded")) {
      item.actionNeeded = clean(body.get("actionNeeded"), 255);
    }
    if (body.containsKey("assignedTo")) {
      Object raw = body.get("assignedTo");
      item.assignedTo = normalizeAssignees(raw == null ? null : String.valueOf(raw));
    }
    if (whenChanged) {
      item.reminderDayBeforeSent = Boolean.FALSE;
      item.reminderMorningSent = Boolean.FALSE;
      item.reminderThirtyMinutesBeforeSent = Boolean.FALSE;
    }
    return null;
  }
  private static String clean(Object raw, int max){
    if (raw == null) return null;
    String value = String.valueOf(raw).trim().replaceAll("\\s+", " ");
    if (value.isBlank()) return null;
    return value.length() > max ? value.substring(0,max).trim() : value;
  }
  @PatchMapping("/items/{id}/assign") public BoardItem assign(@PathVariable UUID id,@RequestBody Map<String,String> body){
    BoardItem item=items.findById(id).orElseThrow(); item.assignedTo=normalizeAssignees(body.get("assignedTo")); return items.save(item);
  }
  @PatchMapping("/items/{id}/done") public BoardItem done(@PathVariable UUID id){
    BoardItem item=items.findById(id).orElseThrow(); item.done=!item.done;
    item.doneAt = item.done ? Instant.now() : null;
    return items.save(item);
  }
  @DeleteMapping("/items/{id}") public void delete(@PathVariable UUID id){
    items.deleteById(id);
  }
}
