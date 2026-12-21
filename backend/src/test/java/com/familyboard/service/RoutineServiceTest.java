package com.familyboard.service;

import com.familyboard.dto.RoutineDtos.RoutineRequest;
import com.familyboard.model.Routine;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoutineServiceTest {

  private static Routine routine(String schedule, String days) {
    Routine r = new Routine();
    r.schedule = schedule;
    r.daysOfWeek = days;
    r.streak = 0;
    return r;
  }

  @Test
  void dailyStreakGrowsAndRestartsAfterAMiss() {
    Routine r = routine("daily", null);
    LocalDate mon = LocalDate.of(2026, 12, 21);
    RoutineService.applyTick(r, mon);
    assertEquals(1, r.streak);
    RoutineService.applyTick(r, mon.plusDays(1));
    assertEquals(2, r.streak);
    // Missed a day: streak restarts at 1.
    RoutineService.applyTick(r, mon.plusDays(3));
    assertEquals(1, r.streak);
    assertEquals(mon.plusDays(3), r.lastDoneDate);
  }

  @Test
  void untickTodayDropsStreakAndFallsBack() {
    Routine r = routine("daily", null);
    LocalDate mon = LocalDate.of(2026, 12, 21);
    RoutineService.applyTick(r, mon);
    RoutineService.applyTick(r, mon.plusDays(1));
    RoutineService.applyTick(r, mon.plusDays(1)); // untick
    assertEquals(1, r.streak);
    assertEquals(mon, r.lastDoneDate);
    RoutineService.applyTick(r, mon.plusDays(1)); // re-tick
    assertEquals(2, r.streak);
  }

  @Test
  void weeklyDueDaysAndStreakAcrossWeeks() {
    // Mon/Wed/Fri routine; 2026-12-21 is a Monday.
    Routine r = routine("weekly", "1,3,5");
    LocalDate mon = LocalDate.of(2026, 12, 21);
    assertTrue(RoutineService.isDue(r, mon));
    assertFalse(RoutineService.isDue(r, mon.plusDays(1)));
    RoutineService.applyTick(r, mon);
    RoutineService.applyTick(r, mon.plusDays(2)); // Wed
    RoutineService.applyTick(r, mon.plusDays(4)); // Fri
    RoutineService.applyTick(r, mon.plusDays(7)); // next Mon
    assertEquals(4, r.streak);
    assertEquals(mon.plusDays(4), RoutineService.previousDue(r, mon.plusDays(7)));
  }

  @Test
  void editPreservesStreakAndRearmsReminder() {
    Routine r = routine("daily", null);
    r.title = "Medicine";
    r.person = "Member One";
    r.kind = "medicine";
    r.time = LocalTime.of(8, 0);
    r.reminder = Boolean.TRUE;
    r.streak = 5;
    r.lastDoneDate = LocalDate.of(2026, 12, 20);
    r.lastReminderDate = LocalDate.of(2026, 12, 20);
    RoutineRequest edit = new RoutineRequest();
    edit.setTitle("Iron tablet");
    edit.setSchedule("weekly");
    edit.setDaysOfWeek("1,3,5");
    edit.setTime("09:30");
    assertNull(RoutineService.applyRoutineEdit(r, edit));
    assertEquals("Iron tablet", r.title);
    assertEquals("weekly", r.schedule);
    assertEquals("1,3,5", r.daysOfWeek);
    assertEquals(LocalTime.of(9, 30), r.time);
    assertEquals(5, r.streak);
    assertEquals(LocalDate.of(2026, 12, 20), r.lastDoneDate);
    assertNull(r.lastReminderDate);
    RoutineRequest invalid = new RoutineRequest();
    invalid.setDaysOfWeek("");
    assertEquals("Pick at least one day of the week",
        RoutineService.applyRoutineEdit(r, invalid));
  }

  @Test
  void normalizeDaysAcceptsCsvAndList() {
    assertEquals("1,3,5", RoutineService.normalizeDays("5,1,3,3,9,x"));
    assertEquals("2,4", RoutineService.normalizeDays(List.of(4, 2)));
    assertNull(RoutineService.normalizeDays(""));
    assertNull(RoutineService.normalizeDays(null));
  }
}
