package com.familyboard.controller;

import com.familyboard.model.BoardItem;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class BoardControllerTest {

  @Test
  void handoffTokenHashIsStableHexAndNotTheToken() {
    String hash = BoardController.sha256Hex("test-token");
    assertEquals(64, hash.length());
    assertEquals(hash, BoardController.sha256Hex("test-token"));
    assertFalse(hash.contains("test-token"));
  }

  private static BoardItem item() {
    BoardItem item = new BoardItem();
    item.title = "Dentist";
    item.person = "Aarushi";
    item.category = "appointment";
    item.date = LocalDate.of(2026, 12, 22);
    item.time = LocalTime.of(12, 20);
    item.location = "Old place";
    item.assignedTo = "Babitha";
    item.reminderDayBeforeSent = Boolean.TRUE;
    item.reminderThirtyMinutesBeforeSent = Boolean.TRUE;
    return item;
  }

  @Test
  void editUpdatesFieldsClearsOptionalAndRearmsReminders() {
    BoardItem item = item();
    Map<String, Object> body = new HashMap<>();
    body.put("title", "  Orthodontics  ");
    body.put("date", "2026-12-23");
    body.put("time", "13:00");
    body.put("location", "");
    body.put("hosts", "Team Memphis");
    body.put("assignedTo", "Babitha,Suresh");
    assertNull(BoardController.applyItemEdit(item, body));
    assertEquals("Orthodontics", item.title);
    assertEquals(LocalDate.of(2026, 12, 23), item.date);
    assertEquals(LocalTime.of(13, 0), item.time);
    assertNull(item.location);
    assertEquals("Team Memphis", item.hosts);
    assertEquals("Babitha,Suresh", item.assignedTo);
    assertFalse(item.reminderDayBeforeSent);
    assertFalse(item.reminderThirtyMinutesBeforeSent);
    // Untouched fields keep their values.
    assertEquals("Aarushi", item.person);
    assertEquals("appointment", item.category);
  }

  @Test
  void shoppingEditCanClearDateButOtherCategoriesCannot() {
    BoardItem item = item();
    item.category = "shopping";
    Map<String, Object> body = new HashMap<>();
    body.put("title", "Milk × 2");
    body.put("date", "");
    body.put("time", "");
    assertNull(BoardController.applyItemEdit(item, body));
    assertNull(item.date);
    assertNull(item.time);

    BoardItem event = item();
    Map<String, Object> bad = new HashMap<>();
    bad.put("date", "");
    assertEquals("Pick a date", BoardController.applyItemEdit(event, bad));
  }

  @Test
  void editRejectsBlankTitleAndBadDate() {
    BoardItem item = item();
    assertEquals("Give it a title",
        BoardController.applyItemEdit(item, Map.of("title", " ")));
    assertEquals("Pick a valid date",
        BoardController.applyItemEdit(item, Map.of("date", "2026-02-30")));
  }

  @Test
  void familyNameNormalizes() {
    assertEquals("Agarwal Pariwar",
        BoardController.normalizeFamilyName("  Agarwal   Pariwar "));
    assertNull(BoardController.normalizeFamilyName(" "));
    assertNull(BoardController.normalizeFamilyName(null));
  }
}
