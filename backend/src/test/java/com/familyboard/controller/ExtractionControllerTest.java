package com.familyboard.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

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
}
