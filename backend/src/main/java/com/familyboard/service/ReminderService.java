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

// Hourly email reminders: day-before and morning-of, each sent once.
// Email goes to the family's recovery address via Resend (v1 channel;
// push notifications need VAPID/service worker and come later).
// Families without a recovery email are skipped. An item is only marked
// sent after Resend accepts the email, so failures retry next hour.
@Service
public class ReminderService {
  private static final Logger log = LoggerFactory.getLogger(ReminderService.class);
  private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("EEE MMM d");
  private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("h:mm a");

  private final BoardItemRepository items;
  private final FamilyRepository families;
  private final RecoveryMailService mail;
  private final ZoneId zone;

  public ReminderService(BoardItemRepository items, FamilyRepository families,
      RecoveryMailService mail,
      @Value("${REMINDER_TIMEZONE:America/Chicago}") String timezone) {
    this.items = items;
    this.families = families;
    this.mail = mail;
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

  private boolean send(BoardItem item, Map<UUID, Optional<Family>> cache, String when) {
    Optional<Family> fam = cache.computeIfAbsent(item.familyId, families::findById);
    if (fam.isEmpty() || fam.get().recoveryEmail == null || fam.get().recoveryEmail.isBlank()) {
      log.debug("Skipping {} reminder for item {}: no recovery email", when, item.id);
      return false;
    }
    String person = item.person == null || item.person.isBlank() ? "" : " (" + item.person + ")";
    String whenText = item.date.format(DATE_FMT)
        + (item.time != null ? " " + item.time.format(TIME_FMT) : "");
    String subject = when + ": " + item.title + person + " " + whenText;
    StringBuilder text = new StringBuilder("Hi,\n\nReminder from your family board:\n\n")
        .append(when).append(": ").append(item.title).append(person)
        .append(" — ").append(whenText).append("\n");
    if (item.assignedTo != null && !item.assignedTo.isBlank())
      text.append("Owner: ").append(item.assignedTo).append("\n");
    if (item.location != null && !item.location.isBlank())
      text.append("Where: ").append(item.location).append("\n");
    if (item.actionNeeded != null && !item.actionNeeded.isBlank())
      text.append("Action: ").append(item.actionNeeded).append("\n");
    text.append("\nOpen your board: https://family-deadline-board.vercel.app/");
    boolean ok = mail.sendEmail(fam.get().recoveryEmail, subject, text.toString());
    if (ok) log.info("{} reminder sent for item {} to family {}", when, item.id, item.familyId);
    return ok;
  }
}
