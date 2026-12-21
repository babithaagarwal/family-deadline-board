package com.familyboard.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

// One family member's own Google connection (read-only Gmail/Calendar).
// Before this, the refresh token lived on Family, so a second person
// connecting overwrote the first person's account and Disconnect
// stopped sync for everyone. Now each member connects their own
// Google account, syncs it hourly, and disconnects only their own.
// The legacy Family.google* columns remain for one-time migration
// (GoogleConnectionService moves them into a row for the first member).
@Entity
@Table(uniqueConstraints = {
    @UniqueConstraint(columnNames = {"familyId", "memberName"}),
    @UniqueConstraint(columnNames = {"familyId", "googleAccount"})
})
public class GoogleConnection {
  @Id public UUID id = UUID.randomUUID();
  public UUID familyId;
  // Board member this connection belongs to (exact member name).
  public String memberName;
  // Google account email when Google tells us (Gmail profile /
  // primary calendar id); used to stop the same account being
  // connected twice under two members and double-syncing.
  // Null when neither source revealed it.
  public String googleAccount;
  // Server-side only: never serialized in API responses.
  @JsonIgnore
  @Column(length = 2048)
  public String refreshToken;
  // Granted sources, comma-separated: "gmail", "calendar", or both.
  @JsonIgnore
  public String sources;
  // Gmail message ids already extracted for THIS account, capped —
  // per account, because message ids differ between mailboxes.
  @JsonIgnore
  @Column(length = 16000)
  public String gmailSeenIdsJson;
  public Long lastSyncAtMillis;
  public Integer lastGmailAdded;
  public Integer lastCalendarAdded;

  public boolean isConnected() {
    return refreshToken != null && !refreshToken.isBlank();
  }

  public List<String> sourceList() {
    List<String> out = new ArrayList<>();
    if (sources == null) return out;
    for (String part : sources.split(",")) {
      String source = part.trim().toLowerCase();
      if ((source.equals("gmail") || source.equals("calendar"))
          && !out.contains(source)) out.add(source);
    }
    return out;
  }

  private static final ObjectMapper MAPPER = new ObjectMapper();

  public LinkedHashSet<String> seenGmailIds() {
    if (gmailSeenIdsJson == null || gmailSeenIdsJson.isBlank()) {
      return new LinkedHashSet<>();
    }
    try {
      List<String> parsed = MAPPER.readValue(gmailSeenIdsJson,
          new TypeReference<List<String>>() {});
      return parsed == null ? new LinkedHashSet<>()
          : new LinkedHashSet<>(parsed);
    } catch (Exception e) {
      return new LinkedHashSet<>();
    }
  }

  // Persist seen ids, dropping the oldest beyond the cap; version
  // markers ("v:...") stay pinned (see Family.rememberGmailIds).
  public void rememberGmailIds(Collection<String> ids, int cap) {
    LinkedHashSet<String> seen = seenGmailIds();
    seen.addAll(ids);
    List<String> kept = new ArrayList<>(seen);
    if (kept.size() > cap) {
      List<String> markers = kept.stream()
          .filter(id -> id.startsWith("v:")).toList();
      List<String> rest = kept.stream()
          .filter(id -> !id.startsWith("v:")).toList();
      int keepRest = Math.max(0, cap - markers.size());
      kept = new ArrayList<>(markers);
      kept.addAll(rest.subList(Math.max(0, rest.size() - keepRest),
          rest.size()));
    }
    try {
      gmailSeenIdsJson = MAPPER.writeValueAsString(kept);
    } catch (Exception e) {
      gmailSeenIdsJson = "[]";
    }
  }
}
