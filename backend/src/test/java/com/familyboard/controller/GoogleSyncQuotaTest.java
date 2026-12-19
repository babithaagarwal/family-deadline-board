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
}
