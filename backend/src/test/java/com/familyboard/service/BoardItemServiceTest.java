package com.familyboard.service;

import com.familyboard.dto.BoardItemDtos.CreateBoardItemRequest;
import com.familyboard.dto.BoardItemDtos.UpdateBoardItemRequest;
import com.familyboard.model.BoardItem;
import com.familyboard.repository.BoardItemRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.UUID;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BoardItemServiceTest {

  @Test
  void handoffTokenHashIsStableHexAndNotTheToken() {
    String hash = FamilyService.sha256Hex("test-token");
    assertEquals(64, hash.length());
    assertEquals(hash, FamilyService.sha256Hex("test-token"));
    assertFalse(hash.contains("test-token"));
  }

  @Test
  void calendarAndGmailReminderForSameAppointmentAreDuplicates() {
    BoardItem calendar = item();
    calendar.title = "Appointment with Example Orthodontics";
    calendar.location = "Example Orthodontics, 100 Main St, Town 12345";
    BoardItem gmail = item();
    gmail.title = "Appointment reminder from Example Orthodontics";
    gmail.location = "100 Main St, Town 12345";
    assertTrue(BoardItemService.isSameAppointment(calendar, gmail));
    gmail.time = LocalTime.of(13, 20);
    assertFalse(BoardItemService.isSameAppointment(calendar, gmail));
  }

  @Test
  void dentalAppointmentDifferentTitlesNoSharedAddressAreDuplicates() {
    BoardItem calendar = item();
    calendar.title = "Appointment with Example Dentist, D.D.S.";
    calendar.person = "Member One";
    calendar.category = "event";
    calendar.location = "Example Dentist, 100 Main St, Town 12345";
    BoardItem gmail = item();
    gmail.title = "dental appointment for Member One";
    gmail.person = "Member One";
    gmail.category = "appointment";
    gmail.location = null;
    gmail.actionNeeded = "Attend dental appointment";
    assertTrue(BoardItemService.isSameAppointment(calendar, gmail));
    // A different person at the same time is a different appointment.
    gmail.person = "Member Two";
    gmail.title = "dental appointment for Member Two";
    assertFalse(BoardItemService.isSameAppointment(calendar, gmail));
    // Two different known addresses stay separate.
    gmail.person = "Member One";
    gmail.title = "dental appointment for Member One";
    gmail.location = "Other Dentist, 200 Oak St, Town 12345";
    assertFalse(BoardItemService.isSameAppointment(calendar, gmail));
  }

  @Test
  void statementAndBillForSameAmountAreDuplicates() {
    BoardItem statement = item();
    statement.title = "Example Clinic Healthcare Statement";
    statement.amount = "$154.55";
    statement.time = null;
    BoardItem bill = item();
    bill.title = "Example Clinic Healthcare Bill";
    bill.amount = "154.55";
    bill.time = null;
    assertTrue(BoardItemService.isSameBill(statement, bill));
    bill.amount = "$200.00";
    assertFalse(BoardItemService.isSameBill(statement, bill));
  }

  private static UpdateBoardItemRequest edit(Map<String, Object> body) {
    UpdateBoardItemRequest request = new UpdateBoardItemRequest();
    body.forEach((key, value) -> {
      String text = value == null ? null : String.valueOf(value);
      switch (key) {
        case "title" -> request.setTitle(text);
        case "person" -> request.setPerson(text);
        case "hosts" -> request.setHosts(text);
        case "category" -> request.setCategory(text);
        case "date" -> request.setDate(text);
        case "time" -> request.setTime(text);
        case "location" -> request.setLocation(text);
        case "amount" -> request.setAmount(text);
        case "actionNeeded" -> request.setActionNeeded(text);
        case "assignedTo" -> request.setAssignedTo(text);
        default -> throw new IllegalArgumentException(key);
      }
    });
    return request;
  }

  private static BoardItem item() {
    BoardItem item = new BoardItem();
    item.title = "Dentist";
    item.person = "Member Two";
    item.category = "appointment";
    item.date = LocalDate.of(2026, 12, 22);
    item.time = LocalTime.of(12, 20);
    item.location = "Old place";
    item.assignedTo = "Member One";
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
    body.put("hosts", "Host One");
    body.put("assignedTo", "Member One,Member Two");
    assertNull(BoardItemService.applyItemEdit(item, edit(body)));
    assertEquals("Orthodontics", item.title);
    assertEquals(LocalDate.of(2026, 12, 23), item.date);
    assertEquals(LocalTime.of(13, 0), item.time);
    assertNull(item.location);
    assertEquals("Host One", item.hosts);
    assertEquals("Member One,Member Two", item.assignedTo);
    assertFalse(item.reminderDayBeforeSent);
    assertFalse(item.reminderThirtyMinutesBeforeSent);
    // Untouched fields keep their values.
    assertEquals("Member Two", item.person);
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
    assertNull(BoardItemService.applyItemEdit(item, edit(body)));
    assertNull(item.date);
    assertNull(item.time);

    BoardItem event = item();
    Map<String, Object> bad = new HashMap<>();
    bad.put("date", "");
    assertEquals("Pick a date", BoardItemService.applyItemEdit(event, edit(bad)));
  }

  @Test
  void editRejectsBlankTitleAndBadDate() {
    BoardItem item = item();
    assertEquals("Give it a title",
        BoardItemService.applyItemEdit(item, edit(Map.of("title", " "))));
    assertEquals("Pick a valid date",
        BoardItemService.applyItemEdit(item, edit(Map.of("date", "2026-02-30"))));
  }

  @Test
  void createKeepsSourceMemberOnlyForSyncedItems() {
    BoardItemRepository repo = mock(BoardItemRepository.class);
    when(repo.save(any(BoardItem.class)))
        .thenAnswer(inv -> inv.getArgument(0));
    BoardItemService service = new BoardItemService(repo,
        mock(FamilyService.class), mock(ReminderService.class),
        mock(FamilyAccessService.class));
    UUID familyId = UUID.randomUUID();
    var synced = service.create(familyId, new CreateBoardItemRequest(
        "School concert", "Member Two", null, "school",
        LocalDate.of(2026, 12, 23), null, null, null, null,
        "Member Two", false, null, "gmail", " Member One ", 0.9));
    assertEquals("gmail", synced.source());
    assertEquals("Member One", synced.sourceMember());
    // Manual items never carry a source member, even if sent one.
    var manual = service.create(familyId, new CreateBoardItemRequest(
        "Dentist", "Member Two", null, "appointment",
        LocalDate.of(2026, 12, 23), null, null, null, null,
        "Member Two", false, null, null, "Member One", null));
    assertNull(manual.source());
    assertNull(manual.sourceMember());
  }

  @Test
  void familyNameNormalizes() {
    assertEquals("Example Family",
        FamilyService.normalizeFamilyName("  Example   Family "));
    assertNull(FamilyService.normalizeFamilyName(" "));
    assertNull(FamilyService.normalizeFamilyName(null));
  }
}
