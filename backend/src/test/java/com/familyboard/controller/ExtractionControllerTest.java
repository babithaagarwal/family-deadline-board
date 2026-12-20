package com.familyboard.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractionControllerTest {

  @Test
  void transientStatusesRetryPermanentOnesDoNot() {
    assertTrue(ExtractionController.isRetryableStatus(408));
    assertTrue(ExtractionController.isRetryableStatus(429));
    assertTrue(ExtractionController.isRetryableStatus(500));
    assertTrue(ExtractionController.isRetryableStatus(503));
    assertFalse(ExtractionController.isRetryableStatus(400));
    assertFalse(ExtractionController.isRetryableStatus(401));
    assertFalse(ExtractionController.isRetryableStatus(404));
  }

  @Test
  void failureReasonsAreClear() {
    assertEquals("busy", ExtractionController.reasonForStatus(503));
    assertEquals("busy", ExtractionController.reasonForStatus(429));
    assertEquals("rejected", ExtractionController.reasonForStatus(400));
    assertEquals("unavailable", ExtractionController.reasonForStatus(404));
    assertTrue(ExtractionController.messageForReason("busy").contains("busy"));
    assertTrue(ExtractionController.messageForReason("unreadable").contains("date"));
  }

  @Test
  void photoWithoutKeyExplainsItself() {
    ExtractionController controller = new ExtractionController("");
    ResponseEntity<Map<String, Object>> res = controller.fromPhoto(Map.of(
        "imageBase64", "aGVsbG8=", "mimeType", "image/jpeg",
        "today", "2026-12-19", "people", List.of("Babitha")));
    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, res.getStatusCode());
    assertEquals("not_configured", res.getBody().get("reason"));
    assertEquals(false, res.getBody().get("retryable"));
  }

  @Test
  void blankPhotoIsBadRequest() {
    ExtractionController controller = new ExtractionController("key");
    ResponseEntity<Map<String, Object>> res =
        controller.fromPhoto(Map.of("imageBase64", ""));
    assertEquals(HttpStatus.BAD_REQUEST, res.getStatusCode());
  }

  private static Map<String, Object> draft(String title, String person,
                                           String sourceText,
                                           double confidence) {
    Map<String, Object> draft = new LinkedHashMap<>();
    draft.put("title", title);
    draft.put("person", person);
    draft.put("hosts", "");
    draft.put("category", "event");
    draft.put("date", "2026-12-25");
    draft.put("time", "18:00");
    draft.put("location", "4747 Denali Park Dr., Collierville");
    draft.put("amount", "");
    draft.put("actionNeeded", "");
    draft.put("sourceText", sourceText);
    draft.put("confidence", confidence);
    return draft;
  }

  private static final List<String> PEOPLE =
      List.of("Babitha", "Suresh", "Aarushi", "Ishita", "Everyone");

  // The Dec 19 invite: model dropped the names (title="Bhajan", no
  // hosts, hedged confidence). Exact name + hosts must come back and
  // confidence must clear the auto-save bar.
  @Test
  void inviteRecoversExactEventNameAndHosts() {
    Map<String, Object> out = ExtractionController.normalizeDraft(
        draft("Bhajan", "Everyone",
            "“Ayyappa Mandala Kaala Bhajan” | Date: December 25th, 2026 "
                + "Time: 6:00 PM | Venue: 4747 Denali Park Dr., Collierville "
                + "| Invited by: Thiru and Anuradha Yennagiri", 0.4),
        PEOPLE, "");
    assertEquals("Ayyappa Mandala Kaala Bhajan", out.get("title"));
    assertEquals("Thiru and Anuradha Yennagiri", out.get("hosts"));
    assertEquals("Everyone", out.get("person"));
    assertTrue((Double) out.get("confidence") >= 0.75);
    assertTrue(String.valueOf(out.get("sourceText"))
        .contains("Thiru and Anuradha Yennagiri"));
  }

  @Test
  void textInviteRecoversNamesFromNoticeItself() {
    String invite = "You are cordially invited to\n"
        + "“Ayyappa Mandala Kaala Bhajan”\n"
        + "Date: December 25th, 2026\nTime: 6:00 PM\n"
        + "Venue: 4747 Denali Park Dr., Collierville\n"
        + "Invited by: Thiru and Anuradha Yennagiri";
    Map<String, Object> out = ExtractionController.normalizeDraft(
        draft("Event", "Everyone", "Date: December 25th, 2026", 0.45),
        PEOPLE, invite);
    assertEquals("Ayyappa Mandala Kaala Bhajan", out.get("title"));
    assertEquals("Thiru and Anuradha Yennagiri", out.get("hosts"));
    assertEquals("Everyone", out.get("person"));
  }

  @Test
  void namedChildEventPersonWinsOverHosts() {
    Map<String, Object> out = ExtractionController.normalizeDraft(
        draft("Birthday Party", "Everyone",
            "Aarushi's Birthday Party | Hosted by Babitha and Suresh", 0.4),
        PEOPLE, "");
    assertEquals("Aarushi's Birthday Party", out.get("title"));
    assertEquals("Aarushi", out.get("person"));
    assertEquals("Babitha and Suresh", out.get("hosts"));
  }

  @Test
  void hostsOnlyFamilyNamesStayEveryone() {
    Map<String, Object> out = ExtractionController.normalizeDraft(
        draft("Spring Festival", "Everyone",
            "Spring Festival | Hosted by Babitha and Suresh", 0.8),
        PEOPLE, "");
    assertEquals("Everyone", out.get("person"));
    assertEquals("Babitha and Suresh", out.get("hosts"));
  }
}
