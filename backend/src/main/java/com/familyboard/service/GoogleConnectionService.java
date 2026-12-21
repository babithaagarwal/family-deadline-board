package com.familyboard.service;

import com.familyboard.model.Family;
import com.familyboard.model.GoogleConnection;
import com.familyboard.repository.FamilyRepository;
import com.familyboard.repository.GoogleConnectionRepository;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

// Per-member Google connections: legacy migration, API summaries,
// member rename/remove carry-over, and token revoke. The sync engine
// itself stays in GoogleSyncController.
@Service
public class GoogleConnectionService {
  private static final Logger log =
      LoggerFactory.getLogger(GoogleConnectionService.class);

  private final GoogleConnectionRepository connections;
  private final FamilyRepository families;
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10)).build();

  public GoogleConnectionService(GoogleConnectionRepository connections,
                                 FamilyRepository families) {
    this.connections = connections;
    this.families = families;
  }

  // All connections for a family, migrating the legacy single
  // Family-level token into a per-member row first (labelled with
  // the first board member — the creator, who connected it).
  public List<GoogleConnection> connectionsFor(Family family) {
    migrateLegacy(family);
    return connections.findByFamilyIdOrderByMemberNameAsc(family.id)
        .stream().filter(GoogleConnection::isConnected).toList();
  }

  public synchronized void migrateLegacy(Family family) {
    if (family.googleRefreshToken == null
        || family.googleRefreshToken.isBlank()) return;
    List<String> members = family.storedMembers();
    String member = members.isEmpty() ? "Family" : members.get(0);
    GoogleConnection existing = connections
        .findByFamilyIdAndMemberNameIgnoreCase(family.id, member)
        .orElse(null);
    if (existing == null) {
      GoogleConnection conn = new GoogleConnection();
      conn.familyId = family.id;
      conn.memberName = member;
      conn.refreshToken = family.googleRefreshToken;
      conn.sources = family.googleSources;
      conn.gmailSeenIdsJson = family.gmailSeenIdsJson;
      conn.lastSyncAtMillis = family.googleLastSyncAtMillis;
      conn.lastGmailAdded = family.googleLastGmailAdded;
      conn.lastCalendarAdded = family.googleLastCalendarAdded;
      connections.save(conn);
    }
    // Clear the legacy columns either way so the token syncs from
    // exactly one place. Aggregate last-sync stays on Family for
    // the Settings one-liner.
    family.googleRefreshToken = null;
    family.googleSources = null;
    family.gmailSeenIdsJson = null;
    families.save(family);
  }

  // Fill the transient aggregate + per-member summaries the API
  // returns on Family (tokens never leave the backend).
  public Family populate(Family family) {
    List<GoogleConnection> conns = connectionsFor(family);
    List<Map<String, Object>> summaries = new ArrayList<>();
    List<String> allSources = new ArrayList<>();
    for (GoogleConnection conn : conns) {
      Map<String, Object> summary = new LinkedHashMap<>();
      summary.put("id", conn.id.toString());
      summary.put("memberName", conn.memberName);
      summary.put("googleAccount", conn.googleAccount);
      summary.put("sources", conn.sourceList());
      summary.put("lastSyncAtMillis", conn.lastSyncAtMillis);
      summary.put("lastGmailAdded", conn.lastGmailAdded);
      summary.put("lastCalendarAdded", conn.lastCalendarAdded);
      summaries.add(summary);
      for (String source : conn.sourceList()) {
        if (!allSources.contains(source)) allSources.add(source);
      }
    }
    family.googleConnections = summaries;
    family.googleConnectedState = !conns.isEmpty();
    family.googleConnectedSourcesState = allSources;
    return family;
  }

  // Member edits carry connections along: a rename renames the
  // connection; removing a member deletes (and revokes) their
  // connection so their mail stops syncing to a board they left.
  public void applyMemberEdits(Family family, Map<String, String> renames,
                               Set<String> removed) {
    if (renames.isEmpty() && removed.isEmpty()) return;
    for (GoogleConnection conn : connectionsFor(family)) {
      if (removed.contains(conn.memberName)) {
        disconnect(conn);
      } else if (renames.containsKey(conn.memberName)) {
        String to = renames.get(conn.memberName);
        // Another connection already owns the new name: keep that
        // one, drop this duplicate.
        boolean clash = connections
            .findByFamilyIdAndMemberNameIgnoreCase(family.id, to)
            .filter(other -> !other.id.equals(conn.id)).isPresent();
        if (clash) disconnect(conn);
        else {
          conn.memberName = to;
          connections.save(conn);
        }
      }
    }
  }

  // Delete one member's connection + revoke at Google best-effort.
  // Other members' connections are untouched.
  public void disconnect(GoogleConnection conn) {
    String refreshToken = conn.refreshToken;
    connections.delete(conn);
    revokeToken(refreshToken);
  }

  public void revokeToken(String refreshToken) {
    if (refreshToken != null && !refreshToken.isBlank()) {
      try {
        String body = "token=" + URLEncoder.encode(
            refreshToken, StandardCharsets.UTF_8);
        http.send(HttpRequest.newBuilder()
            .uri(URI.create("https://oauth2.googleapis.com/revoke"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
      } catch (Exception e) {
        log.warn("Google token revoke failed (deleted locally): {}",
            e.getMessage());
      }
    }
  }
}
