package com.familyboard.controller;

import com.familyboard.model.Routine;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoutineControllerTest {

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
    RoutineController.applyTick(r, mon);
    assertEquals(1, r.streak);
    RoutineController.applyTick(r, mon.plusDays(1));
    assertEquals(2, r.streak);
    // Missed a day: streak restarts at 1.
    RoutineController.applyTick(r, mon.plusDays(3));
    assertEquals(1, r.streak);
    assertEquals(mon.plusDays(3), r.lastDoneDate);
  }

  @Test
  void untickTodayDropsStreakAndFallsBack() {
    Routine r = routine("daily", null);
    LocalDate mon = LocalDate.of(2026, 12, 21);
    RoutineController.applyTick(r, mon);
    RoutineController.applyTick(r, mon.plusDays(1));
    RoutineController.applyTick(r, mon.plusDays(1)); // untick
    assertEquals(1, r.streak);
    assertEquals(mon, r.lastDoneDate);
    RoutineController.applyTick(r, mon.plusDays(1)); // re-tick
    assertEquals(2, r.streak);
  }

  @Test
  void weeklyDueDaysAndStreakAcrossWeeks() {
    // Mon/Wed/Fri routine; 2026-12-21 is a Monday.
    Routine r = routine("weekly", "1,3,5");
    LocalDate mon = LocalDate.of(2026, 12, 21);
    assertTrue(RoutineController.isDue(r, mon));
    assertFalse(RoutineController.isDue(r, mon.plusDays(1)));
    RoutineController.applyTick(r, mon);
    RoutineController.applyTick(r, mon.plusDays(2)); // Wed
    RoutineController.applyTick(r, mon.plusDays(4)); // Fri
    RoutineController.applyTick(r, mon.plusDays(7)); // next Mon
    assertEquals(4, r.streak);
    assertEquals(mon.plusDays(4), RoutineController.previousDue(r, mon.plusDays(7)));
  }

  @Test
  void normalizeDaysAcceptsCsvAndList() {
    assertEquals("1,3,5", RoutineController.normalizeDays("5,1,3,3,9,x"));
    assertEquals("2,4", RoutineController.normalizeDays(List.of(4, 2)));
    assertNull(RoutineController.normalizeDays(""));
    assertNull(RoutineController.normalizeDays(null));
  }
}
