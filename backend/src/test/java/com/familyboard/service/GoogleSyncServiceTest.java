package com.familyboard.service;

import com.familyboard.model.BoardItem;
import com.familyboard.model.Family;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GoogleSyncServiceTest {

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
    Map<String, Object> draft = GoogleSyncService.calendarDraft(
        "Calendar event: Orthodontics appointment\n"
            + "Starts: 2026-12-22T12:20:00-06:00\n"
            + "Location: Example Clinic\n\nMember Two checkup",
        List.of("Member One", "Member Two", "Everyone"));
    assertEquals("Orthodontics appointment", draft.get("title"));
    assertEquals("2026-12-22", draft.get("date"));
    assertEquals("12:20", draft.get("time"));
    assertEquals("Member Two", draft.get("person"));
    assertEquals("event", draft.get("category"));
  }

  @Test
  void calendarDraftDefaultsEveryoneAndHandlesAllDay() {
    Map<String, Object> draft = GoogleSyncService.calendarDraft(
        "Calendar event: Community Festival\nStarts: 2026-12-25\nLocation: \n\n",
        List.of("Member One", "Everyone"));
    assertEquals("Everyone", draft.get("person"));
    assertEquals("2026-12-25", draft.get("date"));
    assertEquals("", draft.get("time"));
    assertNull(GoogleSyncService.calendarDraft("not a calendar event",
        List.of("Everyone")));
    assertNull(GoogleSyncService.calendarDraft(
        "Calendar event: \nStarts: 2026-12-25", List.of("Everyone")));
  }

  @Test
  void earnedStoreCashWithNoExpiryIsKeptWithCheckByDate() {
    // Earned-cash email with no expiry date anywhere in the body.
    Map<String, Object> draft = GoogleSyncService.earnedCashDraft(
        "Email subject: Nice work! Here's your store cash.\n"
            + "From: Kohl's <Kohls@t.kohls.com>\n"
            + "Date: Fri, 18 Dec 2026 15:28:03 -0600\n\n"
            + "Great job! You earned $15.00 Kohl's Cash on order #123.",
        "2026-12-20");
    assertTrue(String.valueOf(draft.get("title")).startsWith("$15 "));
    assertTrue(String.valueOf(draft.get("title")).contains("Cash"));
    assertEquals("coupon", draft.get("category"));
    // Earned Dec 18 + 14 days, labelled check-by, not a fake expiry.
    assertEquals("2027-01-01", draft.get("date"));
    assertTrue(String.valueOf(draft.get("actionNeeded"))
        .contains("Check expiry"));
    assertTrue(GoogleSyncService.meaningfulGmail(draft));
  }

  @Test
  void storeCreditPromosNeverCountAsCoupons() {
    assertNull(GoogleSyncService.earnedCashDraft(
        "Date: Fri, 18 Dec 2026 15:28:03 -0600\n\n"
            + "You earned $20 store credit, use it soon!",
        "2026-12-20"));
    Map<String, Object> storeCredit = Map.of(
        "title", "Unused store credit $20",
        "category", "coupon", "date", "2026-12-31",
        "actionNeeded", "Use your credit before it expires",
        "sourceText", "$20 store credit expires Dec 31",
        "confidence", 0.9);
    assertFalse(GoogleSyncService.meaningfulGmail(storeCredit));
  }

  @Test
  void percentSaleNeedsCodeAndExpiryToBeCoupon() {
    Map<String, Object> sale = Map.of(
        "title", "Example Store 70% off everything", "category", "coupon",
        "date", "2026-12-24", "actionNeeded", "",
        "sourceText", "70% off, expires Dec 24", "confidence", 0.9);
    assertFalse(GoogleSyncService.meaningfulGmail(sale));
    Map<String, Object> code = Map.of(
        "title", "Example Store 50% off prints", "category", "coupon",
        "date", "2026-12-19", "actionNeeded", "",
        "sourceText", "50% off with code ASAP50, expires Dec 19",
        "confidence", 0.9);
    assertTrue(GoogleSyncService.meaningfulGmail(code));
  }

  @Test
  void hourlySyncItemKeepsWhoseAccountItCameFrom() {
    Family family = new Family();
    BoardItem item = GoogleSyncService.toBoardItem(family, Map.of(
        "title", "School concert", "person", "Member Two",
        "category", "school", "date", "2026-12-23", "time", "18:00",
        "source", "calendar", "memberName", "Member One"),
        List.of("Member One", "Member Two", "Everyone"));
    assertEquals("calendar", item.source);
    assertEquals("Member One", item.sourceMember);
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
