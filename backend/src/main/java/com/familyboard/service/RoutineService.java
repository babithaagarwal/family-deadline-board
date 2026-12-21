package com.familyboard.service;

import com.familyboard.dto.RoutineDtos.RoutineRequest;
import com.familyboard.dto.RoutineDtos.RoutineResponse;
import com.familyboard.exception.ApiException;
import com.familyboard.mapper.RoutineMapper;
import com.familyboard.model.Routine;
import com.familyboard.repository.RoutineRepository;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Routine schedule, tick, and streak use cases. */
@Service
@Transactional
public class RoutineService {
  static final Set<String> KINDS = Set.of(
      "medicine", "vitamin", "pregnancy", "kids", "habit", "other");

  private final RoutineRepository routines;
  private final FamilyService families;
  private final FamilyAccessService access;

  public RoutineService(RoutineRepository routines, FamilyService families,
                        FamilyAccessService access) {
    this.routines = routines;
    this.families = families;
    this.access = access;
  }

  @Transactional(readOnly = true)
  public List<RoutineResponse> list(UUID familyId) {
    access.require(familyId);
    families.requireFamily(familyId);
    return routines.findByFamilyIdOrderByTimeAscTitleAsc(familyId).stream()
        .map(RoutineMapper::toResponse)
        .toList();
  }

  public RoutineResponse create(UUID familyId, RoutineRequest request) {
    access.require(familyId);
    families.requireFamily(familyId);
    if (!request.has("title") || str(request.getTitle()).isBlank()) {
      throw ApiException.badRequest("Give the routine a name");
    }
    Routine routine = new Routine();
    routine.familyId = familyId;
    String error = applyRoutineEdit(routine, request);
    if (error != null) throw ApiException.badRequest(error);
    routine.streak = 0;
    return RoutineMapper.toResponse(routines.save(routine));
  }

  public RoutineResponse update(UUID routineId, RoutineRequest request) {
    Routine routine = requireAuthorizedRoutine(routineId);
    String error = applyRoutineEdit(routine, request);
    if (error != null) throw ApiException.badRequest(error);
    return RoutineMapper.toResponse(routines.save(routine));
  }

  public RoutineResponse tick(UUID routineId, LocalDate requestedDate) {
    Routine routine = requireAuthorizedRoutine(routineId);
    LocalDate date = requestedDate == null ? LocalDate.now() : requestedDate;
    if (!isDue(routine, date)) {
      throw ApiException.badRequest("That routine isn't due that day");
    }
    applyTick(routine, date);
    return RoutineMapper.toResponse(routines.save(routine));
  }

  public void delete(UUID routineId) {
    routines.delete(requireAuthorizedRoutine(routineId));
  }

  private Routine requireAuthorizedRoutine(UUID routineId) {
    Routine routine = requireRoutine(routineId);
    access.require(routine.familyId);
    return routine;
  }

  private Routine requireRoutine(UUID routineId) {
    return routines.findById(routineId)
        .orElseThrow(() -> ApiException.notFound("Unknown routine"));
  }

  static String applyRoutineEdit(Routine routine, RoutineRequest request) {
    if (request.has("title")) {
      String title = str(request.getTitle());
      if (title.isBlank()) return "Give the routine a name";
      routine.title = title.length() > 80 ? title.substring(0, 80).trim() : title;
    }
    if (request.has("person")) {
      String person = str(request.getPerson());
      routine.person = person.isBlank() ? "Everyone"
          : person.length() > 40 ? person.substring(0, 40).trim() : person;
    }
    if (request.has("kind")) {
      String kind = str(request.getKind()).toLowerCase(Locale.ROOT);
      routine.kind = KINDS.contains(kind) ? kind : "other";
    }

    boolean whenChanged = false;
    if (request.has("schedule") || request.has("daysOfWeek")) {
      String schedule = request.has("schedule")
          ? ("weekly".equalsIgnoreCase(str(request.getSchedule()))
              ? "weekly" : "daily")
          : routine.schedule;
      String days = "weekly".equals(schedule)
          ? normalizeDays(request.has("daysOfWeek")
              ? request.getDaysOfWeek() : routine.daysOfWeek)
          : null;
      if ("weekly".equals(schedule) && days == null) {
        return "Pick at least one day of the week";
      }
      whenChanged |= !Objects.equals(schedule, routine.schedule)
          || !Objects.equals(days, routine.daysOfWeek);
      routine.schedule = schedule;
      routine.daysOfWeek = days;
    }
    if (request.has("time")) {
      LocalTime time = parseTime(str(request.getTime()));
      whenChanged |= !Objects.equals(time, routine.time);
      routine.time = time;
    }
    if (request.has("reminder")) {
      routine.reminder = !Boolean.FALSE.equals(request.getReminder());
    }
    if (whenChanged) routine.lastReminderDate = null;

    if (routine.person == null) routine.person = "Everyone";
    if (routine.kind == null) routine.kind = "other";
    if (routine.schedule == null) routine.schedule = "daily";
    if (routine.reminder == null) routine.reminder = Boolean.TRUE;
    return null;
  }

  static boolean isDue(Routine routine, LocalDate date) {
    if (!"weekly".equals(routine.schedule)) return true;
    return days(routine).contains(date.getDayOfWeek().getValue());
  }

  static Set<Integer> days(Routine routine) {
    Set<Integer> out = new TreeSet<>();
    if (routine.daysOfWeek != null) {
      for (String part : routine.daysOfWeek.split(",")) {
        try {
          int day = Integer.parseInt(part.trim());
          if (day >= 1 && day <= 7) out.add(day);
        } catch (NumberFormatException ignored) {
          // Skip invalid stored day values.
        }
      }
    }
    return out;
  }

  static LocalDate previousDue(Routine routine, LocalDate date) {
    for (int i = 1; i <= 7; i++) {
      LocalDate candidate = date.minusDays(i);
      if (isDue(routine, candidate)) return candidate;
    }
    return null;
  }

  static void applyTick(Routine routine, LocalDate date) {
    int streak = routine.streak == null ? 0 : routine.streak;
    if (date.equals(routine.lastDoneDate)) {
      streak = Math.max(0, streak - 1);
      routine.lastDoneDate = streak > 0 ? previousDue(routine, date) : null;
    } else {
      LocalDate previous = previousDue(routine, date);
      streak = previous != null && previous.equals(routine.lastDoneDate)
          ? streak + 1 : 1;
      routine.lastDoneDate = date;
    }
    routine.streak = streak;
  }

  static String normalizeDays(Object raw) {
    Set<Integer> out = new TreeSet<>();
    List<?> parts = raw instanceof List<?> list ? list
        : raw == null ? List.of() : List.of(String.valueOf(raw).split(","));
    for (Object part : parts) {
      try {
        int day = Integer.parseInt(String.valueOf(part).trim());
        if (day >= 1 && day <= 7) out.add(day);
      } catch (NumberFormatException ignored) {
        // Skip invalid client day values.
      }
    }
    if (out.isEmpty()) return null;
    StringBuilder joined = new StringBuilder();
    for (int day : out) {
      if (!joined.isEmpty()) joined.append(',');
      joined.append(day);
    }
    return joined.toString();
  }

  private static String str(Object value) {
    return value == null ? "" : String.valueOf(value).trim()
        .replaceAll("\\s+", " ");
  }

  private static LocalTime parseTime(String raw) {
    if (raw == null || raw.isBlank()) return null;
    try {
      return LocalTime.parse(raw.length() == 5 ? raw + ":00" : raw);
    } catch (Exception e) {
      return null;
    }
  }
}
