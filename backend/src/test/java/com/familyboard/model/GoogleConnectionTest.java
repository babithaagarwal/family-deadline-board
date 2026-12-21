package com.familyboard.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Per-member Google connections: each member's account keeps its own
// granted sources and seen-Gmail list, independent of other members.
class GoogleConnectionTest {

  @Test
  void sourcesParsePerConnection() {
    GoogleConnection gmailOnly = new GoogleConnection();
    gmailOnly.sources = "gmail";
    assertEquals(List.of("gmail"), gmailOnly.sourceList());

    GoogleConnection both = new GoogleConnection();
    both.sources = "calendar,gmail,gmail,unknown";
    assertEquals(List.of("calendar", "gmail"), both.sourceList());

    GoogleConnection none = new GoogleConnection();
    assertTrue(none.sourceList().isEmpty());
    assertFalse(none.isConnected());
    none.refreshToken = "token";
    assertTrue(none.isConnected());
  }

  @Test
  void seenGmailIdsArePerConnectionAndCapped() {
    GoogleConnection first = new GoogleConnection();
    GoogleConnection second = new GoogleConnection();
    first.rememberGmailIds(List.of("a", "b"), 500);
    second.rememberGmailIds(List.of("a"), 500);
    // Same message id in two mailboxes: seen lists stay separate.
    assertEquals(2, first.seenGmailIds().size());
    assertEquals(1, second.seenGmailIds().size());

    first.rememberGmailIds(
        IntStream.range(0, 600).mapToObj(i -> "id" + i).toList(), 500);
    assertEquals(500, first.seenGmailIds().size());
    assertFalse(first.seenGmailIds().contains("a"));
  }
}
