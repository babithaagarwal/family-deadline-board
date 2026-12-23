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
import java.util.concurrent.ConcurrentHashMap;

// Reminders, checked every minute so the last one lands on time:
// the day before, then 30 minutes before a timed item starts.
// Items with no time get the morning-of reminder instead (there is
// no start to count back from). Each reminder is sent once. Email
// goes to the family's recovery address via Resend, and web push
// goes to every subscribed phone/browser on the board (VAPID,
// auto-generated + persisted when env vars are unset). An item is
// only marked sent after at least one channel accepts; failures
// retry (throttled to every 5 minutes) until the moment passes.
@Service
public class ReminderService {
  private static final Logger log = LoggerFactory.getLogger(ReminderService.class);
  private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("EEE MMM d");
  private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("h:mm a");

  private final BoardItemRepository items;
  private final RoutineRepository routines;
  private final FamilyRepository families;
  private final RecoveryMailService mail;
  private final PushNotificationService push;
  private final ZoneId zone;
  // Last failed attempt per item+reminder, so the every-minute check
  // does not hammer mail/push when no channel can accept.
  private final Map<String, Instant> lastAttempt = new ConcurrentHashMap<>();

  public ReminderService(BoardItemRepository items, RoutineRepository routines,
      FamilyRepository families,
      RecoveryMailService mail, PushNotificationService push,
      @Value("${REMINDER_TIMEZONE:America/Chicago}") String timezone) {
    this.items = items;
    this.routines = routines;
    this.families = families;
    this.mail = mail;
    this.push = push;
    ZoneId z;
    try { z = ZoneId.of(timezone); }
    catch (Exception e) { log.warn("Bad REMINDER_TIMEZONE {}, using America/Chicago", timezone); z = ZoneId.of("America/Chicago"); }
    this.zone = z;
  }

  @Scheduled(fixedRate = 60_000, initialDelay = 30_000)
  public void sendDueReminders() {
    LocalDateTime now = LocalDateTime.now(zone);
    LocalDate today = now.toLocalDate();
    LocalDate tomorrow = today.plusDays(1);
    Map<UUID, Optional<Family>> familyCache = new HashMap<>();
    for (BoardItem item : items.findByDoneFalseAndDateBetween(today, tomorrow)) {
      boolean dueTomorrow = tomorrow.equals(item.date);
      boolean dueToday = today.equals(item.date);
      // 30 minutes before a timed item (also covers an item added
      // inside that window: it goes out right away, labelled with
      // the minutes actually left). This replaces morning-of for
      // timed items, so they get exactly two reminders.
      if (thirtyMinutesBeforeDue(now, item)
          && !Boolean.TRUE.equals(item.reminderThirtyMinutesBeforeSent)) {
        if (attempt(item, "thirty", () -> send(item, familyCache,
            thirtyMinutesLabel(now, item)))) {
          item.reminderThirtyMinutesBeforeSent = Boolean.TRUE;
          // An after-midnight start can make day-before and
          // 30-minutes-before due together; the 30-minute one
          // supersedes it instead of double-notifying.
          if (dueTomorrow) item.reminderDayBeforeSent = Boolean.TRUE;
          items.save(item);
        }
        continue;
      }
      // Day-before waits for 7am so a long-planned item does not
      // buzz phones at midnight; items added later that day still
      // remind right away.
      if (dueTomorrow && now.getHour() >= 7
          && !Boolean.TRUE.equals(item.reminderDayBeforeSent)) {
        if (attempt(item, "day-before", () -> send(item, familyCache, "Tomorrow"))) {
          item.reminderDayBeforeSent = Boolean.TRUE;
          items.save(item);
        }
      } else if (dueToday && item.time == null
          && !Boolean.TRUE.equals(item.reminderMorningSent)
          && now.getHour() >= 7) {
        // No start time to count back from: morning-of instead.
        if (attempt(item, "morning", () -> send(item, familyCache, "Today"))) {
          item.reminderMorningSent = Boolean.TRUE;
          items.save(item);
        }
      }
    }
  }

  // True from 30 minutes before the start until the start itself.
  static boolean thirtyMinutesBeforeDue(LocalDateTime now, BoardItem item) {
    if (item == null || item.date == null || item.time == null) return false;
    LocalDateTime start = LocalDateTime.of(item.date, item.time);
    return !now.isBefore(start.minusMinutes(30)) && now.isBefore(start);
  }

  static String thirtyMinutesLabel(LocalDateTime now, BoardItem item) {
    long seconds = Duration.between(now,
        LocalDateTime.of(item.date, item.time)).getSeconds();
    long minutes = Math.max(1, Math.min(30, (seconds + 59) / 60));
    return "In " + minutes + (minutes == 1 ? " minute" : " minutes");
  }

  // Run a send at most once per 5 minutes per item+reminder while it
  // keeps failing; a success clears the throttle.
  private boolean attempt(BoardItem item, String kind,
      java.util.function.BooleanSupplier send) {
    String key = item.id + ":" + kind;
    Instant now = Instant.now();
    lastAttempt.entrySet().removeIf(e ->
        e.getValue().isBefore(now.minus(Duration.ofDays(1))));
    Instant last = lastAttempt.get(key);
    if (last != null && last.isAfter(now.minus(Duration.ofMinutes(5))))
      return false;
    lastAttempt.put(key, now);
    boolean ok = send.getAsBoolean();
    if (ok) lastAttempt.remove(key);
    return ok;
  }

  // Routine reminders (medicine, vitamins, pregnancy, habits): push
  // only — a daily email would be clutter — once per scheduled day, at
  // or after the routine's time, skipped once ticked for today.
  // Checked every minute, so it lands at the set time.
  @Scheduled(fixedRate = 60_000, initialDelay = 45_000)
  public void sendRoutineReminders() {
    LocalDate today = LocalDate.now(zone);
    LocalTime now = LocalTime.now(zone);
    for (Routine r : routines.findAll()) {
      if (!Boolean.TRUE.equals(r.reminder) || r.time == null) continue;
      if (today.equals(r.lastDoneDate) || today.equals(r.lastReminderDate)) continue;
      if (now.isBefore(r.time)) continue;
      boolean due = !"weekly".equals(r.schedule)
          || (r.daysOfWeek != null && Arrays.stream(r.daysOfWeek.split(","))
              .map(String::trim)
              .anyMatch(d -> d.equals(String.valueOf(today.getDayOfWeek().getValue()))));
      if (!due) continue;
      String person = r.person == null || r.person.isBlank()
          || "Everyone".equals(r.person) ? "" : " · " + r.person;
      int sent = push.sendToFamily(r.familyId,
          "🔁 " + r.title + person,
          r.title + person + " — tick it in SnapNudge when done ✓",
          "https://snapnudge.vercel.app/");
      if (sent > 0) {
        r.lastReminderDate = today;
        routines.save(r);
        log.info("Routine reminder sent for {} to family {} (pushDevices={})",
            r.title, r.familyId, sent);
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
  public void deletePastSyncedItems() { cleanupPastClutter(null); }

  // Immediate cleanup on board load / sync (not just hourly), so past
  // clutter vanishes as soon as the user syncs or opens the board.
  public int cleanupPastClutter(UUID familyId) {
    List<BoardItem> past = new ArrayList<>(items.findBySourceInAndDateBefore(
        List.of("gmail", "calendar"), LocalDate.now(zone)));
    // Sale/deal/newsletter clutter goes regardless of date (today's
    // H&M/SHEIN/DICK'S sales included), as do job alerts/opportunities,
    // build/deployment/GitHub/Render mail, and trade confirmations:
    // synced items, plus legacy pre-source items with clutter wording.
    // Real coupons only (earned dollar cash/rewards,
    // or a coupon/code with expiry; store-credit promos are clutter), real applied-job interviews with
    // company + date, and manual bills/appointments/school stay.
    List<BoardItem> candidates = new ArrayList<>(
        items.findBySourceIn(List.of("gmail", "calendar")));
    candidates.addAll(items.findAll());
    for (BoardItem item : candidates) {
      if (past.contains(item)) continue;
      String original = (item.title == null ? "" : item.title) + " "
          + (item.actionNeeded == null ? "" : item.actionNeeded) + " "
          + (item.hosts == null ? "" : item.hosts) + " "
          + (item.sourceText == null ? "" : item.sourceText) + " "
          + (item.location == null ? "" : item.location) + " "
          + (item.amount == null ? "" : item.amount);
      String all = original.toLowerCase();
      boolean synced = item.source != null;
      boolean saleClutter = all.matches(".*(\\bsale\\b|\\bdeals?\\b|sweaters?"
          + "|newsletter|morning edition|daily edition|happy holidays"
          + "|holiday note|bus departure|free shipping"
          + "|shop now|shop the|check deals|review offer).*");
      boolean mailClutter = all.matches(".*(build (failed|failure|error)"
          + "|deployment|github notification|github\\.com|render\\.com"
          + "|vercel|pull request|trade confirmations?"
          + "|brokerage statement|order (executed|filled)"
          + "|job alerts?|job opportunit|job listings?|jobs for you"
          + "|recommended jobs|new jobs|roles closing|developer roles"
          + "|closing fast|hiring now|open roles|career opportunit"
          + "|jobs matching|job recommendations?).*");
      boolean jobClutter = all.matches(
          ".*(\\bjobs?\\b|interview|recruiter|\\bhiring\\b).*")
          && !(realJobAction(all, original) && item.date != null);
      boolean promoCredit = all.matches(".*(fabletics|store credit"
          + "|member credit|vip credit|promotional credit|bonus credit"
          + "|unused credit).*");
      boolean realCoupon = realCoupon(all, item.category);
      // A synced coupon that is not real, and synced store-credit
      // promos filed under any non-core category, are clutter.
      boolean coreCategory = List.of("bill", "school", "appointment")
          .contains(item.category == null ? "" : item.category);
      boolean fakeCoupon = synced && !realCoupon
          && ("coupon".equals(item.category)
              || (promoCredit && !coreCategory));
      boolean pastLegacy = item.date != null
          && item.date.isBefore(LocalDate.now(zone))
          && ("coupon".equals(item.category) || saleClutter);
      boolean legacyCategory = List.of("coupon", "event", "other")
          .contains(item.category == null ? "" : item.category);
      boolean clutterCategory = legacyCategory
          || "signup".equals(item.category);
      // Gmail broadcast announcements already on the board (team /
      // committee selections, open registrations, newsletters) go
      // too, unless the item shows a personal registration/invite/
      // school action for a named member. Manual and Calendar items
      // are never touched by this rule.
      boolean broadcastClutter = "gmail".equals(item.source)
          && List.of("signup", "event", "school", "other")
              .contains(item.category == null ? "" : item.category)
          && (GoogleSyncService.broadcastAnnouncement(all)
              || (("signup".equals(item.category)
                      || "event".equals(item.category))
                  && all.matches(".*\\b(register|registration"
                      + "|sign[ -]?up|enroll|enrollment|applications?)\\b.*")))
          && !GoogleSyncService.personalToFamily(
              java.util.Map.of(
                  "title", item.title == null ? "" : item.title,
                  "person", item.person == null ? "" : item.person,
                  "category", item.category == null ? "" : item.category,
                  "actionNeeded",
                      item.actionNeeded == null ? "" : item.actionNeeded,
                  "hosts", item.hosts == null ? "" : item.hosts,
                  "sourceText",
                      item.sourceText == null ? "" : item.sourceText),
              all, original,
              item.person == null ? List.of() : List.of(item.person));
      if (broadcastClutter
          || ((saleClutter && !realCoupon) && (synced || legacyCategory))
          || (promoCredit && !realCoupon && !coreCategory
              && (synced || legacyCategory
                  || "signup".equals(item.category)))
          || ((mailClutter || jobClutter) && (synced || clutterCategory))
          || fakeCoupon || pastLegacy) past.add(item);
    }
    if (familyId != null) past.removeIf(i -> !familyId.equals(i.familyId));
    if (!past.isEmpty()) {
      items.deleteAll(past);
      log.info("Auto-deleted {} past Google-synced item(s)", past.size());
    }
    return past.size();
  }

  // Same real-coupons-only rule as GoogleSyncService: earned
  // dollar cash/rewards (no "credit"), or a coupon/code with expiry.
  static boolean realCoupon(String all, String category) {
    if (!"coupon".equals(category)) return false;
    if (all.matches(".*(fabletics|store credit|member credit|vip credit"
        + "|promotional credit|bonus credit|unused credit).*")) {
      return false;
    }
    boolean dollarCash = all.matches(
        ".*(\\$\\s*\\d.*\\b(cash|rewards?)\\b"
            + "|\\b(cash|rewards?)\\b.*\\$\\s*\\d).*");
    boolean expiry = all.matches(
        ".*(expir|valid (until|through|thru)|use by|redeem by|check by).*");
    boolean code = all.matches(
        ".*\\b(coupon|promo code|code\\s*[:#]?\\s*[a-z0-9]{3,})\\b.*");
    return dollarCash || (expiry && code);
  }

  // Same rule as GoogleSyncService: interview scheduled/invited,
  // phone screen, assessment due, or application action-required,
  // plus a named company ("Interview with Acme", "Acme interview").
  private static boolean realJobAction(String all, String original) {
    boolean action = all.matches(".*(interview (scheduled|invitation|invite|with"
        + "|confirmed)|invitation to interview|schedule (your|an) interview"
        + "|phone screen|onsite interview|assessment (due|invitation)"
        + "|complete (your|the) (application|assessment|questionnaire)"
        + "|application[^.]*action required"
        + "|action required[^.]*application).*");
    if (!action) return false;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile(
        "\\b(?:with|at|from|for)\\s+([A-Z][A-Za-z0-9&.-]+)"
        + "|\\b([A-Z][A-Za-z0-9&.-]+)\\s+(?:interview|assessment|application)\\b")
        .matcher(original);
    java.util.Set<String> generic = java.util.Set.of("Interview", "Application",
        "Action", "Required", "Schedule", "Your", "The", "Remote", "Developer",
        "Software", "Job", "Opportunity", "Roles", "Closing", "Fast", "Team",
        "Hiring", "Careers", "Indeed", "LinkedIn", "Phone", "Screen",
        "Assessment", "Complete", "Invitation");
    while (m.find()) {
      String company = m.group(1) != null ? m.group(1) : m.group(2);
      if (company != null && !generic.contains(company)) return true;
    }
    return false;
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
