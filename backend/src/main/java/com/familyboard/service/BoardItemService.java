package com.familyboard.service;

import com.familyboard.dto.BoardItemDtos.BoardItemResponse;
import com.familyboard.dto.BoardItemDtos.CreateBoardItemRequest;
import com.familyboard.dto.BoardItemDtos.UpdateBoardItemRequest;
import com.familyboard.exception.ApiException;
import com.familyboard.mapper.BoardItemMapper;
import com.familyboard.model.BoardItem;
import com.familyboard.repository.BoardItemRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Board/shopping item use cases; repositories stay behind this layer. */
@Service
@Transactional
public class BoardItemService {
  static final Set<String> CATEGORIES = Set.of(
      "school", "appointment", "bill", "coupon", "signup", "event",
      "shopping", "other");

  private final BoardItemRepository items;
  private final FamilyService families;
  private final ReminderService reminders;
  private final FamilyAccessService access;

  public BoardItemService(BoardItemRepository items, FamilyService families,
                          ReminderService reminders,
                          FamilyAccessService access) {
    this.items = items;
    this.families = families;
    this.reminders = reminders;
    this.access = access;
  }

  @Transactional(readOnly = false)
  public List<BoardItemResponse> list(UUID familyId) {
    access.require(familyId);
    families.requireFamily(familyId);
    reminders.cleanupPastClutter(familyId);
    mergeDuplicates(familyId);
    return items.findByFamilyIdOrderByDateAscTimeAsc(familyId).stream()
        .map(BoardItemMapper::toResponse)
        .toList();
  }

  // The same appointment can arrive twice with different titles
  // (Calendar event + Gmail reminder). Merge those into one card:
  // same date, time and street address, with overlapping title
  // words. The richer card wins; assignees are unioned.
  private void mergeDuplicates(UUID familyId) {
    List<BoardItem> all =
        new ArrayList<>(items.findByFamilyIdOrderByDateAscTimeAsc(familyId));
    Set<UUID> removed = new HashSet<>();
    for (int i = 0; i < all.size(); i++) {
      BoardItem a = all.get(i);
      if (removed.contains(a.id)) continue;
      for (int j = i + 1; j < all.size(); j++) {
        BoardItem b = all.get(j);
        if (removed.contains(b.id)
            || !(isSameAppointment(a, b) || isSameBill(a, b)
                || isExactDuplicate(a, b))) continue;
        BoardItem keep = richness(a) >= richness(b) ? a : b;
        BoardItem drop = keep == a ? b : a;
        // Paid/done on either copy means the merged card is done, so
        // reminders stop instead of nagging from the duplicate.
        if (drop.done && !keep.done) {
          keep.done = true;
          keep.doneAt = drop.doneAt;
        }
        if ((keep.person == null || "Everyone".equals(keep.person))
            && drop.person != null && !"Everyone".equals(drop.person)) {
          keep.person = drop.person;
        }
        if (keep.hosts == null) keep.hosts = drop.hosts;
        if (keep.source == null) keep.source = drop.source;
        if (keep.sourceMember == null) keep.sourceMember = drop.sourceMember;
        if (keep.location == null) keep.location = drop.location;
        if (keep.actionNeeded == null) keep.actionNeeded = drop.actionNeeded;
        Set<String> assignees = new LinkedHashSet<>();
        for (String raw : new String[]{keep.assignedTo, drop.assignedTo}) {
          if (raw != null) {
            for (String name : raw.split(",")) {
              if (!name.isBlank()) assignees.add(name.trim());
            }
          }
        }
        assignees.remove("Everyone");
        if (!assignees.isEmpty()) {
          keep.assignedTo = String.join(",", assignees);
        }
        items.save(keep);
        items.delete(drop);
        removed.add(drop.id);
        if (drop == a) break;
      }
    }
  }

  private static int richness(BoardItem item) {
    int score = 0;
    if (item.person != null && !"Everyone".equals(item.person)) score += 2;
    if (item.hosts != null) score += 1;
    if (item.location != null) score += 1;
    if (item.actionNeeded != null) score += 1;
    return score;
  }

  static boolean isSameAppointment(BoardItem a, BoardItem b) {
    if (a.date == null || !a.date.equals(b.date)) return false;
    if (a.time == null || !a.time.equals(b.time)) return false;
    String placeA = placeKey(a.location);
    String placeB = placeKey(b.location);
    boolean samePlace = !placeA.isEmpty() && placeA.equals(placeB);
    Set<String> wordsA = titleWords(a.title);
    wordsA.retainAll(titleWords(b.title));
    if (samePlace && wordsA.size() >= 2) return true;
    // Same person, same date/time, same appointment kind (dental,
    // medical, …) is one appointment even when titles share no words
    // ("Appointment with Example Dentist, D.D.S." vs "dental
    // appointment for Member One") and only one copy has an address.
    // Two different known addresses still mean two appointments.
    if (!placeA.isEmpty() && !placeB.isEmpty() && !samePlace) return false;
    String kindA = appointmentKind(appointmentText(a));
    String kindB = appointmentKind(appointmentText(b));
    if (kindA.isEmpty() || !kindA.equals(kindB)) return false;
    boolean samePerson = a.person != null && b.person != null
        && !"Everyone".equalsIgnoreCase(a.person)
        && a.person.equalsIgnoreCase(b.person);
    return samePerson || samePlace;
  }

  private static String appointmentText(BoardItem item) {
    return (item.title == null ? "" : item.title) + " "
        + (item.location == null ? "" : item.location) + " "
        + (item.actionNeeded == null ? "" : item.actionNeeded) + " "
        + (item.category == null ? "" : item.category);
  }

  // Appointment kind from title/location/category wording, or "" when
  // the item does not look like an appointment at all. Shared with
  // Google sync dedupe keys (keep the frontend copy in line).
  static String appointmentKind(String text) {
    String all = (text == null ? "" : text).toLowerCase(Locale.ROOT);
    if (all.matches(".*\\b(dental|dentist|dds|d\\.d\\.s|orthodont\\w*)\\b.*")) {
      return "dental";
    }
    if (all.matches(".*\\b(doctor|clinic|medical|checkup|check-up"
        + "|pediatric\\w*|physician|hospital|therapy|therapist)\\b.*")) {
      return "medical";
    }
    if (all.matches(".*\\b(vision|optometr\\w*|eye exam)\\b.*")) {
      return "vision";
    }
    if (all.matches(".*\\bappointment\\b.*")) return "appointment";
    return "";
  }

  // The same bill can arrive twice with slightly different titles
  // ("... Statement" + "... Bill"). Same due date, same amount and
  // overlapping title words means one bill, not two.
  static boolean isSameBill(BoardItem a, BoardItem b) {
    if (a.date == null || !a.date.equals(b.date)) return false;
    String amountA = amountKey(a.amount);
    if (amountA.isEmpty() || !amountA.equals(amountKey(b.amount))) {
      return false;
    }
    Set<String> wordsA = titleWords(a.title);
    wordsA.retainAll(titleWords(b.title));
    return wordsA.size() >= 2;
  }

  // Exact copies (same title, date and time) are one item, however
  // they arrived — e.g. a reminder added twice.
  static boolean isExactDuplicate(BoardItem a, BoardItem b) {
    return a.title != null && a.title.equalsIgnoreCase(b.title)
        && a.date != null && a.date.equals(b.date)
        && Objects.equals(a.time, b.time)
        && Objects.equals(a.category, b.category);
  }

  private static String amountKey(String amount) {
    if (amount == null) return "";
    return amount.replaceAll("[^0-9.]", "");
  }

  // Street number + ZIP from an address, e.g. "756|38120".
  static String placeKey(String location) {
    if (location == null) return "";
    java.util.regex.Matcher street =
        java.util.regex.Pattern.compile("\\b(\\d{2,6})\\b").matcher(location);
    java.util.regex.Matcher zip =
        java.util.regex.Pattern.compile("\\b(\\d{5})(?:-\\d{4})?\\b").matcher(location);
    if (!street.find() || !zip.find()) return "";
    return street.group(1) + "|" + zip.group(1);
  }

  private static Set<String> titleWords(String title) {
    Set<String> stop = Set.of("appointment", "reminder", "with", "from",
        "the", "and", "for", "attend");
    Set<String> words = new HashSet<>();
    if (title == null) return words;
    for (String word : title.toLowerCase(Locale.ROOT)
        .replaceAll("[^a-z0-9]+", " ").split(" ")) {
      if (word.length() > 2 && !stop.contains(word)) words.add(word);
    }
    return words;
  }

  public BoardItemResponse create(UUID familyId,
                                  CreateBoardItemRequest request) {
    access.require(familyId);
    families.requireFamily(familyId);
    BoardItem item = new BoardItem();
    item.familyId = familyId;
    item.title = clean(request.title(), 512);
    if (item.title == null) throw ApiException.badRequest("Give it a title");
    item.person = clean(request.person(), 40);
    if (item.person == null) item.person = "Everyone";
    item.hosts = clean(request.hosts(), 512);
    item.category = normalizeCategory(request.category());
    item.date = request.date();
    if (item.date == null && !"shopping".equals(item.category)) {
      throw ApiException.badRequest("Pick a date");
    }
    item.time = request.time();
    item.location = clean(request.location(), 255);
    item.amount = clean(request.amount(), 255);
    item.actionNeeded = clean(request.actionNeeded(), 255);
    item.assignedTo = normalizeAssignees(request.assignedTo());
    item.done = Boolean.TRUE.equals(request.done());
    item.doneAt = item.done ? Instant.now() : null;
    item.sourceText = clean(request.sourceText(), 2000);
    item.source = normalizeSource(request.source());
    // Only Google-synced items carry whose account they came from.
    item.sourceMember = item.source == null
        ? null : clean(request.sourceMember(), 40);
    item.confidence = request.confidence();
    return BoardItemMapper.toResponse(items.save(item));
  }

  public BoardItemResponse update(UUID itemId,
                                  UpdateBoardItemRequest request) {
    BoardItem item = requireAuthorizedItem(itemId);
    String error = applyItemEdit(item, request);
    if (error != null) throw ApiException.badRequest(error);
    return BoardItemMapper.toResponse(items.save(item));
  }

  public BoardItemResponse assign(UUID itemId, String assignedTo) {
    BoardItem item = requireAuthorizedItem(itemId);
    item.assignedTo = normalizeAssignees(assignedTo);
    return BoardItemMapper.toResponse(items.save(item));
  }

  public BoardItemResponse toggleDone(UUID itemId) {
    BoardItem item = requireAuthorizedItem(itemId);
    item.done = !item.done;
    item.doneAt = item.done ? Instant.now() : null;
    return BoardItemMapper.toResponse(items.save(item));
  }

  public void delete(UUID itemId) {
    BoardItem item = requireAuthorizedItem(itemId);
    items.delete(item);
  }

  private BoardItem requireAuthorizedItem(UUID itemId) {
    BoardItem item = requireItem(itemId);
    access.require(item.familyId);
    return item;
  }

  private BoardItem requireItem(UUID itemId) {
    return items.findById(itemId)
        .orElseThrow(() -> ApiException.notFound("Unknown item"));
  }

  static String applyItemEdit(BoardItem item,
                              UpdateBoardItemRequest request) {
    if (request.has("title")) {
      String title = clean(request.getTitle(), 512);
      if (title == null) return "Give it a title";
      item.title = title;
    }
    if (request.has("person")) {
      String person = clean(request.getPerson(), 40);
      item.person = person == null ? "Everyone" : person;
    }
    if (request.has("hosts")) item.hosts = clean(request.getHosts(), 512);
    if (request.has("category")) {
      item.category = normalizeCategory(request.getCategory());
    }

    boolean whenChanged = false;
    if (request.has("date")) {
      String raw = clean(request.getDate(), 10);
      LocalDate date = null;
      if (raw != null) {
        try {
          date = LocalDate.parse(raw);
        } catch (Exception e) {
          return "Pick a valid date";
        }
      }
      if (date == null && !"shopping".equals(item.category)) {
        return "Pick a date";
      }
      whenChanged |= !Objects.equals(date, item.date);
      item.date = date;
    }
    if (request.has("time")) {
      String raw = clean(request.getTime(), 8);
      LocalTime time = null;
      if (raw != null) {
        try {
          time = LocalTime.parse(raw.length() == 5 ? raw + ":00" : raw);
        } catch (Exception e) {
          return "Pick a valid time";
        }
      }
      whenChanged |= !Objects.equals(time, item.time);
      item.time = time;
    }
    if (request.has("location")) {
      item.location = clean(request.getLocation(), 255);
    }
    if (request.has("amount")) item.amount = clean(request.getAmount(), 255);
    if (request.has("actionNeeded")) {
      item.actionNeeded = clean(request.getActionNeeded(), 255);
    }
    if (request.has("assignedTo")) {
      item.assignedTo = normalizeAssignees(request.getAssignedTo());
    }
    if (whenChanged) {
      item.reminderDayBeforeSent = Boolean.FALSE;
      item.reminderMorningSent = Boolean.FALSE;
      item.reminderThirtyMinutesBeforeSent = Boolean.FALSE;
    }
    return null;
  }

  static String normalizeAssignees(String raw) {
    LinkedHashSet<String> names = new LinkedHashSet<>();
    if (raw != null) {
      for (String part : raw.split(",")) {
        String name = part.trim().replaceAll("\\s+", " ");
        if (name.equalsIgnoreCase("Everyone")) return "Everyone";
        if (!name.isBlank()) {
          names.add(name.length() > 40 ? name.substring(0, 40).trim() : name);
        }
        if (names.size() >= 12) break;
      }
    }
    return names.isEmpty() ? "Everyone" : String.join(",", names);
  }

  private static String normalizeCategory(String raw) {
    String category = clean(raw, 40);
    return category != null
        && CATEGORIES.contains(category.toLowerCase(Locale.ROOT))
        ? category.toLowerCase(Locale.ROOT) : "other";
  }

  private static String normalizeSource(String raw) {
    String source = clean(raw, 40);
    if (source == null) return null;
    source = source.toLowerCase(Locale.ROOT);
    return source.equals("gmail") || source.equals("calendar") ? source : null;
  }

  private static String clean(Object raw, int max) {
    if (raw == null) return null;
    String value = String.valueOf(raw).trim().replaceAll("\\s+", " ");
    if (value.isBlank()) return null;
    return value.length() > max ? value.substring(0, max).trim() : value;
  }
}
