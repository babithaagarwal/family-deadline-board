package com.familyboard.service;

import com.familyboard.model.BoardItem;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReminderServiceTest {

  private static BoardItem item(LocalDate date, LocalTime time) {
    BoardItem item = new BoardItem();
    item.date = date;
    item.time = time;
    return item;
  }

  @Test
  void thirtyMinuteWindowOpensExactlyThirtyMinutesBefore() {
    BoardItem bhajan = item(LocalDate.of(2026, 12, 25), LocalTime.of(18, 0));
    assertFalse(ReminderService.thirtyMinutesBeforeDue(
        LocalDateTime.of(2026, 12, 25, 17, 29, 59), bhajan));
    assertTrue(ReminderService.thirtyMinutesBeforeDue(
        LocalDateTime.of(2026, 12, 25, 17, 30), bhajan));
    assertTrue(ReminderService.thirtyMinutesBeforeDue(
        LocalDateTime.of(2026, 12, 25, 17, 59), bhajan));
    // At/after the start it is too late to remind.
    assertFalse(ReminderService.thirtyMinutesBeforeDue(
        LocalDateTime.of(2026, 12, 25, 18, 0), bhajan));
    assertEquals("In 30 minutes", ReminderService.thirtyMinutesLabel(
        LocalDateTime.of(2026, 12, 25, 17, 30), bhajan));
    // Added inside the window: label shows the minutes actually left.
    assertEquals("In 10 minutes", ReminderService.thirtyMinutesLabel(
        LocalDateTime.of(2026, 12, 25, 17, 50), bhajan));
    assertEquals("In 1 minute", ReminderService.thirtyMinutesLabel(
        LocalDateTime.of(2026, 12, 25, 17, 59, 30), bhajan));
  }

  @Test
  void afterMidnightStartRemindsTheEveningBefore() {
    BoardItem early = item(LocalDate.of(2026, 12, 26), LocalTime.of(0, 15));
    assertTrue(ReminderService.thirtyMinutesBeforeDue(
        LocalDateTime.of(2026, 12, 25, 23, 45), early));
    assertFalse(ReminderService.thirtyMinutesBeforeDue(
        LocalDateTime.of(2026, 12, 25, 23, 44), early));
  }

  @Test
  void untimedItemsHaveNoThirtyMinuteReminder() {
    BoardItem bill = item(LocalDate.of(2026, 12, 25), null);
    assertFalse(ReminderService.thirtyMinutesBeforeDue(
        LocalDateTime.of(2026, 12, 25, 17, 30), bill));
    assertFalse(ReminderService.thirtyMinutesBeforeDue(
        LocalDateTime.of(2026, 12, 25, 17, 30), null));
  }

  @Test
  void cleanupKeepsEarnedCashDropsStoreCredit() {
    assertTrue(ReminderService.realCoupon(
        "$15 store cash check expiry in the store app check by 2027-01-01",
        "coupon"));
    assertFalse(ReminderService.realCoupon(
        "unused store credit $20 expires dec 31", "coupon"));
    assertFalse(ReminderService.realCoupon(
        "$20 store credit expires dec 31", "coupon"));
    assertTrue(ReminderService.realCoupon(
        "example store 50% off code save50 expires dec 19", "coupon"));
    assertFalse(ReminderService.realCoupon(
        "example store 70% off expires dec 24", "coupon"));
  }
}
