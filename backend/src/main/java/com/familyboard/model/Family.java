package com.familyboard.model;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.*;
import java.util.*;
@Entity
public class Family {
  @Id public UUID id = UUID.randomUUID();
  public String name;
  @Column(unique=true) public String inviteCode;
  public String recoveryEmail;
  // Family member names as a JSON array, e.g. ["Mom","Dad","Kid"].
  // Null on boards created before members were asked at create time;
  // BoardController derives + persists them from existing items/photos
  // on first join/read (migration), so those boards keep their names.
  @JsonIgnore
  @Column(length=4000)
  public String membersJson;
  // One-time repair flag: the original Agarwal Pariwar board migrated
  // with only the names found on its items (just "Aarushi"), so
  // BoardController restores its four members once, then sets this so
  // later Menu edits (including removals) stick. Null on old rows.
  @JsonIgnore
  @Column(columnDefinition = "boolean default false")
  public Boolean membersRestored = Boolean.FALSE;
  // Parsed members, populated before every API response.
  @Transient
  public List<String> members = List.of();
  // LEGACY single Google connection (pre per-member sync). Moved
  // into a GoogleConnection row on first read/sync, then cleared.
  // Server-side only: never serialized in API responses.
  @JsonIgnore
  @Column(length=2048)
  public String googleRefreshToken;
  // Which Google sources were granted at connect time, comma-separated:
  // "gmail", "calendar", or "gmail,calendar". Server-side only.
  @JsonIgnore
  public String googleSources;
  // Last completed Google sync (hourly server job or a phone's Sync
  // now / on-open auto-sync, whichever ran latest) and how many new
  // items it added per source. Null added = that source was not part
  // of the sync. Shown in Settings; server-stored so every phone —
  // and the hourly job's additions — tell the same story.
  // Gmail message ids already extracted (kept or filtered), newest
  // last, capped. Hourly sync used to re-extract the same 50 messages
  // every hour and burn the free Gemini quota, so photo reads hit
  // "AI is busy". Seen ids are skipped before any AI call; ids whose
  // extraction failed (AI busy) are NOT stored, so they retry later.
  @JsonIgnore
  @Column(length=16000)
  public String gmailSeenIdsJson;
  // Per-member Google connections, populated before API responses
  // by GoogleConnectionService (summaries only, never tokens).
  @Transient
  public List<Map<String, Object>> googleConnections = List.of();
  @JsonIgnore
  @Transient
  public Boolean googleConnectedState;
  @JsonIgnore
  @Transient
  public List<String> googleConnectedSourcesState;
  public Long googleLastSyncAtMillis;
  public Integer googleLastGmailAdded;
  public Integer googleLastCalendarAdded;

  // Connection state for the UI (token itself stays @JsonIgnore above):
  // the board home hides the Connect button once this is true, and
  // auto-sync runs on app open. Granted sources let every phone show
  // the same Gmail/Calendar ticks.
  public boolean isGoogleConnected() {
    if (googleConnectedState != null) return googleConnectedState;
    return googleRefreshToken != null && !googleRefreshToken.isBlank();
  }
  public List<String> getGoogleConnectedSources() {
    if (googleConnectedSourcesState != null) {
      return googleConnectedSourcesState;
    }
    if (!isGoogleConnected() || googleSources == null) return List.of();
    List<String> out = new ArrayList<>();
    for (String part : googleSources.split(",")) {
      String source = part.trim().toLowerCase();
      if ((source.equals("gmail") || source.equals("calendar"))
          && !out.contains(source)) out.add(source);
    }
    return out;
  }

  private static final ObjectMapper MAPPER = new ObjectMapper();

  // Members stored in membersJson; empty when unset/unparseable.
  public List<String> storedMembers() {
    if (membersJson == null || membersJson.isBlank()) return List.of();
    try {
      List<String> parsed = MAPPER.readValue(membersJson,
          new TypeReference<List<String>>() {});
      return parsed == null ? List.of() : parsed;
    } catch (Exception e) {
      return List.of();
    }
  }

  // Seen Gmail ids in stored order (oldest first); empty when unset.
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

  // Persist seen ids, dropping the oldest beyond the cap (the Gmail
  // query only looks back 30 days, so old ids never reappear anyway).
  public void rememberGmailIds(Collection<String> ids, int cap) {
    LinkedHashSet<String> seen = seenGmailIds();
    seen.addAll(ids);
    List<String> kept = new ArrayList<>(seen);
    if (kept.size() > cap) {
      // Version markers ("v:...") stay pinned so a one-time seen-list
      // reset does not re-trigger when old ids fall off the cap.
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

  public void applyMembers(List<String> names) {
    members = names == null ? List.of() : List.copyOf(names);
    try {
      membersJson = MAPPER.writeValueAsString(members);
    } catch (Exception e) {
      membersJson = "[]";
    }
  }
}
