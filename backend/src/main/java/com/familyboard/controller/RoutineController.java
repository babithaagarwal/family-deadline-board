package com.familyboard.controller;
import com.familyboard.model.Routine;
import com.familyboard.repository.RoutineRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

// Routines: daily/weekly medicine, vitamins, pregnancy care, kids'
// habits. One tick per scheduled day, shared across the family's
// phones, with a streak of consecutive scheduled days ticked.
@RestController @RequestMapping("/api")
public class RoutineController {
  private final RoutineRepository routines;
  public RoutineController(RoutineRepository routines){ this.routines=routines; }

  static final Set<String> KINDS =
      Set.of("medicine","vitamin","pregnancy","kids","habit","other");

  @GetMapping("/families/{familyId}/routines")
  public List<Routine> list(@PathVariable UUID familyId){
    return routines.findByFamilyIdOrderByTimeAscTitleAsc(familyId);
  }

  @PostMapping("/families/{familyId}/routines")
  public ResponseEntity<?> add(@PathVariable UUID familyId,
      @RequestBody Map<String,Object> body){
    String title = str(body.get("title"));
    if (title.isBlank()) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
          .body(Map.of("error", "Give the routine a name"));
    }
    Routine r = new Routine();
    r.familyId = familyId;
    r.title = title.length() > 80 ? title.substring(0,80).trim() : title;
    String person = str(body.get("person"));
    r.person = person.isBlank() ? "Everyone"
        : person.length() > 40 ? person.substring(0,40).trim() : person;
    String kind = str(body.get("kind")).toLowerCase(Locale.ROOT);
    r.kind = KINDS.contains(kind) ? kind : "other";
    r.schedule = "weekly".equalsIgnoreCase(str(body.get("schedule")))
        ? "weekly" : "daily";
    r.daysOfWeek = "weekly".equals(r.schedule)
        ? normalizeDays(body.get("daysOfWeek")) : null;
    if ("weekly".equals(r.schedule) && r.daysOfWeek == null) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
          .body(Map.of("error", "Pick at least one day of the week"));
    }
    r.time = parseTime(str(body.get("time")));
    r.reminder = !Boolean.FALSE.equals(body.get("reminder"));
    r.streak = 0;
    return ResponseEntity.ok(routines.save(r));
  }

  // Tick / untick for one scheduled day. The phone sends its local
  // date so "today" is the family's today, not the server's.
  @PatchMapping("/routines/{id}/tick")
  public ResponseEntity<?> tick(@PathVariable UUID id,
      @RequestBody(required = false) Map<String,String> body){
    Routine r = routines.findById(id).orElseThrow();
    LocalDate date = parseDate(body == null ? null : body.get("date"));
    if (date == null) date = LocalDate.now();
    if (!isDue(r, date)) {
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
          .body(Map.of("error", "That routine isn't due that day"));
    }
    applyTick(r, date);
    return ResponseEntity.ok(routines.save(r));
  }

  @DeleteMapping("/routines/{id}")
  public void delete(@PathVariable UUID id){ routines.deleteById(id); }

  // --- schedule / streak logic (unit-tested) ---

  static boolean isDue(Routine r, LocalDate date){
    if (!"weekly".equals(r.schedule)) return true;
    return days(r).contains(date.getDayOfWeek().getValue());
  }

  static Set<Integer> days(Routine r){
    Set<Integer> out = new TreeSet<>();
    if (r.daysOfWeek != null) for (String part : r.daysOfWeek.split(",")) {
      try {
        int d = Integer.parseInt(part.trim());
        if (d >= 1 && d <= 7) out.add(d);
      } catch (NumberFormatException ignored) { /* skip bad day */ }
    }
    return out;
  }

  // The scheduled day just before `date` (null if weekly with no days).
  static LocalDate previousDue(Routine r, LocalDate date){
    for (int i = 1; i <= 7; i++) {
      LocalDate d = date.minusDays(i);
      if (isDue(r, d)) return d;
    }
    return null;
  }

  // Tick today: streak grows only when the previous scheduled day was
  // ticked too, otherwise it restarts at 1. Untick today: streak drops
  // by one and lastDone falls back to the previous scheduled day.
  static void applyTick(Routine r, LocalDate date){
    int streak = r.streak == null ? 0 : r.streak;
    if (date.equals(r.lastDoneDate)) {
      streak = Math.max(0, streak - 1);
      r.lastDoneDate = streak > 0 ? previousDue(r, date) : null;
    } else {
      LocalDate prev = previousDue(r, date);
      streak = prev != null && prev.equals(r.lastDoneDate) ? streak + 1 : 1;
      r.lastDoneDate = date;
    }
    r.streak = streak;
  }

  private static String str(Object v){
    return v == null ? "" : String.valueOf(v).trim().replaceAll("\\s+", " ");
  }

  // Accept "1,3,5" or a JSON list [1,3,5]; ISO days 1=Mon … 7=Sun.
  static String normalizeDays(Object raw){
    Set<Integer> out = new TreeSet<>();
    List<?> parts = raw instanceof List<?> list ? list
        : raw == null ? List.of() : List.of(String.valueOf(raw).split(","));
    for (Object part : parts) {
      try {
        int d = Integer.parseInt(String.valueOf(part).trim());
        if (d >= 1 && d <= 7) out.add(d);
      } catch (NumberFormatException ignored) { /* skip bad day */ }
    }
    if (out.isEmpty()) return null;
    StringBuilder sb = new StringBuilder();
    for (int d : out) { if (sb.length() > 0) sb.append(","); sb.append(d); }
    return sb.toString();
  }

  private static LocalTime parseTime(String raw){
    if (raw == null || raw.isBlank()) return null;
    try { return LocalTime.parse(raw.length() == 5 ? raw + ":00" : raw); }
    catch (Exception e) { return null; }
  }

  private static LocalDate parseDate(String raw){
    if (raw == null || raw.isBlank()) return null;
    try { return LocalDate.parse(raw.trim()); }
    catch (Exception e) { return null; }
  }
}
