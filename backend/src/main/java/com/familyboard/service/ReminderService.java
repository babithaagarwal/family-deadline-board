package com.familyboard.service;
import com.familyboard.model.*;
import com.familyboard.repository.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

// Hourly reminders: day-before and morning-of, each sent once.
// Email goes to the family's recovery address via Resend, and web
// push goes to every subscribed phone/browser on the board (VAPID,
// auto-generated + persisted when env vars are unset). An item is only
// marked sent after at least one channel accepts, so failures retry
// next hour.
@Service
public class ReminderService {
  private static final Logger log = LoggerFactory.getLogger(ReminderService.class);
  private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("EEE MMM d");
  private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("h:mm a");

  private final BoardItemRepository items;
  private final FamilyRepository families;
  private final RecoveryMailService mail;
  private final PushNotificationService push;
  private final ZoneId zone;

  public ReminderService(BoardItemRepository items, FamilyRepository families,
      RecoveryMailService mail, PushNotificationService push,
      @Value("${REMINDER_TIMEZONE:America/Chicago}") String timezone) {
    this.items = items;
    this.families = families;
    this.mail = mail;
    this.push = push;
    ZoneId z;
    try { z = ZoneId.of(timezone); }
    catch (Exception e) { log.warn("Bad REMINDER_TIMEZONE {}, using America/Chicago", timezone); z = ZoneId.of("America/Chicago"); }
    this.zone = z;
  }

  @Scheduled(fixedRate = 3_600_000, initialDelay = 60_000)
  public void sendDueReminders() {
    LocalDate today = LocalDate.now(zone);
    LocalDate tomorrow = today.plusDays(1);
    int hour = LocalTime.now(zone).getHour();
    Map<UUID, Optional<Family>> familyCache = new HashMap<>();
    for (BoardItem item : items.findByDoneFalseAndDateBetween(today, tomorrow)) {
      boolean dueTomorrow = tomorrow.equals(item.date);
      boolean dueToday = today.equals(item.date);
      if (dueTomorrow && !Boolean.TRUE.equals(item.reminderDayBeforeSent)) {
        if (send(item, familyCache, "Tomorrow")) {
          item.reminderDayBeforeSent = Boolean.TRUE;
          items.save(item);
        }
      } else if (dueToday && !Boolean.TRUE.equals(item.reminderMorningSent) && hour >= 7) {
        if (send(item, familyCache, "Today")) {
          item.reminderMorningSent = Boolean.TRUE;
          items.save(item);
        }
      }
    }
  }

  // Hourly cleanup: bought shopping items delete themselves a day
  // after being checked off, so the Bought list never piles up.
  // Items bought before doneAt existed get stamped now, giving them
  // the same one-day grace instead of vanishing on deploy.
  @Scheduled(fixedRate = 3_600_000, initialDelay = 120_000)
  public void deleteOldBoughtItems() {
    Instant now = Instant.now();
    for (BoardItem item : items.findByCategoryAndDoneTrueAndDoneAtIsNull("shopping")) {
      item.doneAt = now;
      items.save(item);
    }
    List<BoardItem> old = items.findByCategoryAndDoneTrueAndDoneAtBefore(
        "shopping", now.minus(Duration.ofHours(24)));
    if (!old.isEmpty()) {
      items.deleteAll(old);
      log.info("Auto-deleted {} bought shopping item(s) older than a day", old.size());
    }
  }

  // Daily cleanup (checked hourly): Google-synced items whose date has
  // passed delete themselves, so yesterday's sales/notices never pile
  // up under Today. Manual/photo/voice items (source null) are kept.
  @Scheduled(fixedRate = 3_600_000, initialDelay = 180_000)
  public void deletePastSyncedItems() {
    List<BoardItem> past = new ArrayList<>(items.findBySourceInAndDateBefore(
        List.of("gmail", "calendar"), LocalDate.now(zone)));
    // Legacy clutter synced before the source column existed: past
    // coupons/sales/newsletters/greetings/build alerts go too. Past
    // manual bills/appointments/school items are never touched.
    for (BoardItem item : items.findByDateBefore(LocalDate.now(zone))) {
      if (past.contains(item)) continue;
      String title = item.title == null ? "" : item.title.toLowerCase();
      if ("coupon".equals(item.category)
          || title.matches(".*(sale|% off|newsletter|happy holidays"
              + "|holiday note|build failed|bus departure).*")) {
        past.add(item);
      }
    }
    if (!past.isEmpty()) {
      items.deleteAll(past);
      log.info("Auto-deleted {} past Google-synced item(s)", past.size());
    }
  }

  private boolean send(BoardItem item, Map<UUID, Optional<Family>> cache, String when) {
    Optional<Family> fam = cache.computeIfAbsent(item.familyId, families::findById);
    if (fam.isEmpty()) {
      log.debug("Skipping {} reminder for item {}: unknown family", when, item.id);
      return false;
    }
    String person = item.person == null || item.person.isBlank() ? "" : " (" + item.person + ")";
    String whenText = item.date.format(DATE_FMT)
        + (item.time != null ? " " + item.time.format(TIME_FMT) : "");
    String subject = when + ": " + item.title + person + " " + whenText;
    StringBuilder text = new StringBuilder("Hi,\n\nReminder from SnapNudge:\n\n")
        .append(when).append(": ").append(item.title).append(person)
        .append(" — ").append(whenText).append("\n");
    if (item.assignedTo != null && !item.assignedTo.isBlank())
      text.append("Owner: ").append(item.assignedTo.replace(",", ", ")).append("\n");
    if (item.location != null && !item.location.isBlank())
      text.append("Where: ").append(item.location).append("\n");
    if (item.actionNeeded != null && !item.actionNeeded.isBlank())
      text.append("Action: ").append(item.actionNeeded).append("\n");
    text.append("\nOpen your board: https://snapnudge.vercel.app/");
    boolean emailOk = fam.get().recoveryEmail != null && !fam.get().recoveryEmail.isBlank()
        && mail.sendEmail(fam.get().recoveryEmail, subject, text.toString());
    String owners = item.assignedTo == null || item.assignedTo.isBlank()
        || item.assignedTo.equals("Everyone") ? ""
        : " · " + item.assignedTo.replace(",", ", ");
    int pushSent = push.sendToFamily(item.familyId, subject,
        when + ": " + item.title + person + " — " + whenText + owners,
        "https://snapnudge.vercel.app/");
    boolean ok = emailOk || pushSent > 0;
    if (ok) log.info("{} reminder sent for item {} to family {} (email={}, pushDevices={})",
        when, item.id, item.familyId, emailOk, pushSent);
    return ok;
  }
}
