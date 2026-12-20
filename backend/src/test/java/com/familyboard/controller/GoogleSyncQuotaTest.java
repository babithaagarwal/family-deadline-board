package com.familyboard.controller;

import com.familyboard.model.Family;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GoogleSyncQuotaTest {

  @Test
  void seenGmailIdsRoundTripAndCapDropsOldest() {
    Family family = new Family();
    assertTrue(family.seenGmailIds().isEmpty());
    family.rememberGmailIds(List.of("a", "b", "c"), 500);
    assertEquals(List.of("a", "b", "c"),
        List.copyOf(family.seenGmailIds()));
    // Re-remembering a seen id does not duplicate it.
    family.rememberGmailIds(List.of("b", "d"), 500);
    assertEquals(4, family.seenGmailIds().size());
    // Cap keeps only the newest ids.
    family.rememberGmailIds(
        IntStream.range(0, 600).mapToObj(i -> "id" + i).toList(), 500);
    assertEquals(500, family.seenGmailIds().size());
    assertFalse(family.seenGmailIds().contains("a"));
    assertTrue(family.seenGmailIds().contains("id599"));
  }

  @Test
  void calendarDraftParsesWithoutAi() {
    Map<String, Object> draft = GoogleSyncController.calendarDraft(
        "Calendar event: Orthodontics appointment\n"
            + "Starts: 2026-12-22T12:20:00-06:00\n"
            + "Location: Team Memphis Orthodontics\n\nAarushi checkup",
        List.of("Babitha", "Aarushi", "Everyone"));
    assertEquals("Orthodontics appointment", draft.get("title"));
    assertEquals("2026-12-22", draft.get("date"));
    assertEquals("12:20", draft.get("time"));
    assertEquals("Aarushi", draft.get("person"));
    assertEquals("event", draft.get("category"));
  }

  @Test
  void calendarDraftDefaultsEveryoneAndHandlesAllDay() {
    Map<String, Object> draft = GoogleSyncController.calendarDraft(
        "Calendar event: Ayyappa Bhajan\nStarts: 2026-12-25\nLocation: \n\n",
        List.of("Babitha", "Everyone"));
    assertEquals("Everyone", draft.get("person"));
    assertEquals("2026-12-25", draft.get("date"));
    assertEquals("", draft.get("time"));
    assertNull(GoogleSyncController.calendarDraft("not a calendar event",
        List.of("Everyone")));
    assertNull(GoogleSyncController.calendarDraft(
        "Calendar event: \nStarts: 2026-12-25", List.of("Everyone")));
  }

  @Test
  void kohlsCashWithNoExpiryIsKeptWithCheckByDate() {
    // The real Dec 18 email: no expiry date anywhere in the body.
    Map<String, Object> draft = GoogleSyncController.earnedCashDraft(
        "Email subject: Nice work! Here's your Kohl's Cash.\n"
            + "From: Kohl's <Kohls@t.kohls.com>\n"
            + "Date: Fri, 18 Dec 2026 15:28:03 -0600\n\n"
            + "Great job! You earned $15.00 Kohl's Cash on order #123.",
        "2026-12-20");
    assertEquals("$15 Kohl's Cash", draft.get("title"));
    assertEquals("coupon", draft.get("category"));
    // Earned Dec 18 + 14 days, labelled check-by, not a fake expiry.
    assertEquals("2027-01-01", draft.get("date"));
    assertTrue(String.valueOf(draft.get("actionNeeded"))
        .contains("Check expiry"));
    assertTrue(GoogleSyncController.meaningfulGmail(draft));
  }

  @Test
  void storeCreditPromosNeverCountAsCoupons() {
    assertNull(GoogleSyncController.earnedCashDraft(
        "Date: Fri, 18 Dec 2026 15:28:03 -0600\n\n"
            + "You earned $20 Fabletics store credit, use it soon!",
        "2026-12-20"));
    Map<String, Object> fabletics = Map.of(
        "title", "Fabletics unused store credit $20",
        "category", "coupon", "date", "2026-12-31",
        "actionNeeded", "Use your credit before it expires",
        "sourceText", "$20 store credit expires Dec 31",
        "confidence", 0.9);
    assertFalse(GoogleSyncController.meaningfulGmail(fabletics));
  }

  @Test
  void percentSaleNeedsCodeAndExpiryToBeCoupon() {
    Map<String, Object> sale = Map.of(
        "title", "Gap 70% off everything", "category", "coupon",
        "date", "2026-12-24", "actionNeeded", "",
        "sourceText", "70% off, expires Dec 24", "confidence", 0.9);
    assertFalse(GoogleSyncController.meaningfulGmail(sale));
    Map<String, Object> code = Map.of(
        "title", "Walgreens 50% off prints", "category", "coupon",
        "date", "2026-12-19", "actionNeeded", "",
        "sourceText", "50% off with code ASAP50, expires Dec 19",
        "confidence", 0.9);
    assertTrue(GoogleSyncController.meaningfulGmail(code));
  }

  @Test
  void seenResetMarkerSurvivesCap() {
    Family family = new Family();
    family.rememberGmailIds(List.of("v:only-real-coupons-1"), 500);
    family.rememberGmailIds(
        IntStream.range(0, 600).mapToObj(i -> "id" + i).toList(), 500);
    assertTrue(family.seenGmailIds().contains("v:only-real-coupons-1"));
    assertEquals(500, family.seenGmailIds().size());
  }
}
