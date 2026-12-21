package com.familyboard.service;

import com.familyboard.dto.IntegrationDtos.ExtractPhotoRequest;
import com.familyboard.exception.ApiException;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractionServiceTest {
  @BeforeEach
  void authenticateFamily() {
    SecurityContextHolder.getContext().setAuthentication(
        new UsernamePasswordAuthenticationToken(UUID.randomUUID(), null,
            List.of(new SimpleGrantedAuthority("ROLE_FAMILY"))));
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }


  @Test
  void transientStatusesRetryPermanentOnesDoNot() {
    assertTrue(ExtractionService.isRetryableStatus(408));
    assertTrue(ExtractionService.isRetryableStatus(429));
    assertTrue(ExtractionService.isRetryableStatus(500));
    assertTrue(ExtractionService.isRetryableStatus(503));
    assertFalse(ExtractionService.isRetryableStatus(400));
    assertFalse(ExtractionService.isRetryableStatus(401));
    assertFalse(ExtractionService.isRetryableStatus(404));
  }

  @Test
  void failureReasonsAreClear() {
    assertEquals("busy", ExtractionService.reasonForStatus(503));
    assertEquals("busy", ExtractionService.reasonForStatus(429));
    assertEquals("rejected", ExtractionService.reasonForStatus(400));
    assertEquals("unavailable", ExtractionService.reasonForStatus(404));
    assertTrue(ExtractionService.messageForReason("busy").contains("busy"));
    assertTrue(ExtractionService.messageForReason("unreadable").contains("date"));
  }

  @Test
  void photoWithoutKeyExplainsItself() {
    ExtractionService service = new ExtractionService("", new FamilyAccessService(null));
    ApiException ex = assertThrows(ApiException.class, () -> service.fromPhoto(
        new ExtractPhotoRequest("aGVsbG8=", "image/jpeg", "2026-12-19",
            List.of("Member One"), null)));
    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.status());
    assertEquals("not_configured", ex.reason());
    assertEquals(false, ex.retryable());
  }

  @Test
  void blankPhotoIsBadRequest() {
    ExtractionService service = new ExtractionService("key", new FamilyAccessService(null));
    ApiException ex = assertThrows(ApiException.class, () -> service.fromPhoto(
        new ExtractPhotoRequest("", null, null, null, null)));
    assertEquals(HttpStatus.BAD_REQUEST, ex.status());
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
    draft.put("location", "123 Example Street");
    draft.put("amount", "");
    draft.put("actionNeeded", "");
    draft.put("sourceText", sourceText);
    draft.put("confidence", confidence);
    return draft;
  }

  private static final List<String> PEOPLE =
      List.of("Member One", "Member Two", "Member Three", "Member Four", "Everyone");

  // Invite example: model dropped the names (title="Festival", no
  // hosts, hedged confidence). Exact name + hosts must come back and
  // confidence must clear the auto-save bar.
  @Test
  void inviteRecoversExactEventNameAndHosts() {
    Map<String, Object> out = ExtractionService.normalizeDraft(
        draft("Festival", "Everyone",
            "“Spring Community Festival” | Date: December 25th, 2026 "
                + "Time: 6:00 PM | Venue: 123 Example Street "
                + "| Invited by: Host One and Host Two", 0.4),
        PEOPLE, "");
    assertEquals("Spring Community Festival", out.get("title"));
    assertEquals("Host One and Host Two", out.get("hosts"));
    assertEquals("Everyone", out.get("person"));
    assertTrue((Double) out.get("confidence") >= 0.75);
    assertTrue(String.valueOf(out.get("sourceText"))
        .contains("Host One and Host Two"));
  }

  @Test
  void textInviteRecoversNamesFromNoticeItself() {
    String invite = "You are cordially invited to\n"
        + "“Spring Community Festival”\n"
        + "Date: December 25th, 2026\nTime: 6:00 PM\n"
        + "Venue: 123 Example Street\n"
        + "Invited by: Host One and Host Two";
    Map<String, Object> out = ExtractionService.normalizeDraft(
        draft("Event", "Everyone", "Date: December 25th, 2026", 0.45),
        PEOPLE, invite);
    assertEquals("Spring Community Festival", out.get("title"));
    assertEquals("Host One and Host Two", out.get("hosts"));
    assertEquals("Everyone", out.get("person"));
  }

  @Test
  void namedChildEventPersonWinsOverHosts() {
    Map<String, Object> out = ExtractionService.normalizeDraft(
        draft("Birthday Party", "Everyone",
            "Member Three's Birthday Party | Hosted by Member One and Member Two", 0.4),
        PEOPLE, "");
    assertEquals("Member Three's Birthday Party", out.get("title"));
    assertEquals("Member Three", out.get("person"));
    assertEquals("Member One and Member Two", out.get("hosts"));
  }

  @Test
  void hostsOnlyFamilyNamesStayEveryone() {
    Map<String, Object> out = ExtractionService.normalizeDraft(
        draft("Spring Festival", "Everyone",
            "Spring Festival | Hosted by Member One and Member Two", 0.8),
        PEOPLE, "");
    assertEquals("Everyone", out.get("person"));
    assertEquals("Member One and Member Two", out.get("hosts"));
  }
}
