package com.familyboard.service;

import com.familyboard.model.BoardItem;
import com.familyboard.model.Family;
import com.familyboard.model.GoogleConnection;
import com.familyboard.model.HomeHandoffToken;
import com.familyboard.model.OAuthStateToken;
import com.familyboard.repository.BoardItemRepository;
import com.familyboard.repository.FamilyRepository;
import com.familyboard.repository.GoogleConnectionRepository;
import com.familyboard.repository.HomeHandoffTokenRepository;
import com.familyboard.repository.OAuthStateTokenRepository;
import com.familyboard.dto.IntegrationDtos.GoogleConnectLinkRequest;
import com.familyboard.dto.IntegrationDtos.GoogleConnectLinkResponse;
import com.familyboard.dto.IntegrationDtos.GoogleDisconnectRequest;
import com.familyboard.dto.IntegrationDtos.GoogleDisconnectResponse;
import com.familyboard.dto.IntegrationDtos.GoogleSourceCounts;
import com.familyboard.dto.IntegrationDtos.GoogleSyncRequest;
import com.familyboard.dto.IntegrationDtos.GoogleSyncResponse;
import com.familyboard.dto.IntegrationDtos.GoogleSyncResultRequest;
import com.familyboard.dto.IntegrationDtos.GoogleSyncResultResponse;
import com.familyboard.exception.ApiException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Live Gmail and/or Google Calendar sync (read-only). Connect once;
// the server then syncs hourly on its own (saving new title+date
// items server-side and pushing a notification when something new
// lands, so families hear about it without opening the app), and
// the frontend also auto-syncs silently on app open (throttled).
// The family picks Gmail only, Calendar only, or both; connect requests
// only the chosen scopes and sync only fetches the chosen sources.
//
// OAuth 2.0 authorization-code flow, server-side: the browser is sent to
// Google consent, Google redirects back to /api/google/callback, and the
// refresh token is stored on that member's GoogleConnection row (never
// returned in API JSON). Each family member connects their own Google
// account; sync reads every connection and dedupes across them, and
// disconnect removes only that member's connection.
// POST /api/families/{id}/google/sync reads recent date-and-reminder Gmail
// messages (only ones not extracted before, capped per sync so the
// shared Gemini quota stays available for photo reads) and upcoming
// Calendar events (parsed directly, no AI), and returns PROPOSED items plus
// per-source found/kept/skipped counts (also logged server-side).
// That endpoint saves nothing; the frontend auto-saves title+date
// items and shows Add/Dismiss for the rest. The hourly scheduled job
// below runs the same fetch/extract, dedupes against the board, and
// saves new title+date items itself (dateless ones still wait for a
// manual Sync now confirm card).
//
// Requires GOOGLE_CLIENT_ID + GOOGLE_CLIENT_SECRET (see
// docs/google-sync-setup.md). Without them every endpoint returns
// 503 {"error":"Google sync not configured"}.
@Service
public class GoogleSyncService {
  private static final Logger log = LoggerFactory.getLogger(GoogleSyncService.class);
  private static final String GMAIL_SCOPE =
      "https://www.googleapis.com/auth/gmail.readonly";
  private static final String CALENDAR_SCOPE =
      "https://www.googleapis.com/auth/calendar.readonly";
  private static final List<String> ALL_SOURCES = List.of("gmail", "calendar");
  // Meaningful only: money due, school forms/deadlines, appointments,
  // RSVP/sign-ups, deliveries needing action, real coupons only
  // (earned dollar cash/rewards, or a coupon/code 40%+ / $-off with
  // expiry — never store-credit promos), and real applied-job
  // interviews/action-required. No sale/promo/newsletter, job-alert,
  // build/deployment, or trade-confirmation terms — those flooded
  // the board. Extraction + the strict filter in addProposal enforce
  // the rest.
  private static final String GMAIL_QUERY =
      "newer_than:30d (\"payment due\" OR \"amount due\" OR \"balance due\""
      + " OR \"bill is due\" OR \"statement is ready\" OR \"statement ready\""
      + " OR autopay OR \"minimum payment\" OR tuition OR \"due date\""
      + " OR \"past due\" OR deadline OR \"permission slip\" OR \"form due\""
      + " OR \"please return\" OR \"please sign\" OR \"sign and return\""
      + " OR ParentSquare OR \"school form\" OR \"field trip\""
      + " OR \"action required\" OR appointment OR RSVP OR \"sign up by\""
      + " OR \"registration closes\" OR \"registration deadline\""
      + " OR enrollment OR \"out for delivery\" OR \"arriving today\""
      + " OR \"arriving tomorrow\" OR \"interview scheduled\""
      + " OR \"invitation to interview\" OR \"schedule your interview\""
      + " OR \"phone screen\" OR \"assessment due\""
      + " OR \"Kohl's Cash\" OR \"cash earned\" OR \"rewards earned\""
      + " OR \"coupon code\" OR \"promo code\""
      + " OR \"40% off\" OR \"45% off\" OR \"50% off\" OR \"55% off\""
      + " OR \"60% off\" OR \"70% off\" OR \"75% off\" OR \"80% off\")"
      + " -category:social"
      + " -\"build failed\" -\"build failure\" -\"deployment ready\""
      + " -newsletter -\"job alert\" -\"job opportunity\""
      + " -\"roles closing\" -\"developer roles\""
      + " -\"trade confirmation\" -\"trade confirmations\""
      + " -fabletics -\"store credit\" -\"member credit\""
      + " -\"unused credit\" -\"promotional credit\""
      + " -from:github.com -from:render.com -from:vercel.com";

  // AI quota guard: extract at most this many NEW Gmail messages per
  // sync (seen ids are skipped free); the rest wait for the next sync
  // instead of one hourly run burning the whole free Gemini quota
  // that photo reads need. Calendar needs no AI at all (parsed
  // directly), capped only to avoid flooding the board in one sync.
  private static final int MAX_GMAIL_EXTRACT_PER_SYNC = 10;
  private static final int MAX_CALENDAR_PER_SYNC = 50;
  private static final int MAX_SEEN_GMAIL_IDS = 500;
  // One-time seen-list reset marker: mail extracted under the old
  // coupon rules (for example earned store cash dropped for having no
  // expiry date, a store-credit promo kept) is re-scanned
  // once under the real-coupons-only rules, then seen again.
  private static final String SEEN_RESET_MARKER = "v:only-real-coupons-1";
  private static final List<String> CATEGORIES = List.of(
      "school", "appointment", "bill", "coupon", "signup", "event",
      "shopping", "other");
  private static final DateTimeFormatter PUSH_DATE_FMT =
      DateTimeFormatter.ofPattern("EEE MMM d");

  private final FamilyRepository families;
  private final GoogleConnectionRepository googleConnections;
  private final GoogleConnectionService googleConnectionService;
  private final BoardItemRepository items;
  private final PushNotificationService push;
  private final ReminderService reminders;
  private final ExtractionService extraction;
  private final FamilyAccessService access;
  private final OAuthStateTokenRepository oauthTokens;
  private final HomeHandoffTokenRepository handoffs;
  private final String clientId;
  private final String clientSecret;
  private final String redirectUri;
  private final String frontendUrl;
  private final JsonMapper mapper = JsonMapper.builder().build();
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10)).build();

  public GoogleSyncService(
      FamilyRepository families,
      GoogleConnectionRepository googleConnections,
      GoogleConnectionService googleConnectionService,
      BoardItemRepository items,
      PushNotificationService push,
      ReminderService reminders,
      ExtractionService extraction,
      FamilyAccessService access,
      OAuthStateTokenRepository oauthTokens,
      HomeHandoffTokenRepository handoffs,
      @Value("${GOOGLE_CLIENT_ID:}") String clientId,
      @Value("${GOOGLE_CLIENT_SECRET:}") String clientSecret,
      @Value("${GOOGLE_REDIRECT_URI:https://family-deadline-board-api.onrender.com/api/google/callback}")
          String redirectUri,
      @Value("${FRONTEND_URL:https://snapnudge.vercel.app}") String frontendUrl) {
    this.families = families;
    this.googleConnections = googleConnections;
    this.googleConnectionService = googleConnectionService;
    this.items = items;
    this.push = push;
    this.reminders = reminders;
    this.extraction = extraction;
    this.access = access;
    this.oauthTokens = oauthTokens;
    this.handoffs = handoffs;
    this.clientId = clientId;
    this.clientSecret = clientSecret;
    this.redirectUri = redirectUri;
    this.frontendUrl = frontendUrl.replaceAll("/$", "");
  }

  private boolean configured() {
    return clientId != null && !clientId.isBlank()
        && clientSecret != null && !clientSecret.isBlank();
  }

  // Step 1a: an authenticated board session creates a short-lived,
  // single-use connect link. Browser redirects cannot send the Bearer
  // access token, and the family id alone must never start OAuth.
  public GoogleConnectLinkResponse createConnectLink(
      UUID familyId, GoogleConnectLinkRequest request) {
    access.require(familyId);
    if (!configured()) throw notConfigured();
    List<String> chosen = request == null || request.sources() == null
        ? List.of() : parseSources(String.join(",", request.sources()));
    if (chosen.isEmpty()) {
      throw error(HttpStatus.BAD_REQUEST, "Pick Gmail, Calendar, or both");
    }
    Family family = families.findById(familyId)
        .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Unknown family"));
    String memberName = resolveMember(family,
        request == null ? null : request.memberName());
    if (memberName == null) {
      throw error(HttpStatus.BAD_REQUEST,
          "Pick who is connecting — add them as a board member first");
    }
    IssuedOAuthToken issued = issueOAuthToken(
        familyId, memberName, chosen, "connect", 10 * 60_000L);
    String base = redirectUri.replaceFirst("/api/google/callback$", "");
    return new GoogleConnectLinkResponse(
        base + "/api/google/connect?token=" + enc(issued.rawToken()),
        issued.expiresAtMillis());
  }

  // Step 1b: consume the one-time connect link and send the browser to
  // Google consent with a separate one-time callback state token.
  public String connectUrl(String token) {
    if (!configured()) throw notConfigured();
    OAuthStateToken connect = consumeOAuthToken(token, "connect");
    if (connect == null) {
      throw error(HttpStatus.BAD_REQUEST,
          "That Google connect link expired — tap Connect again");
    }
    List<String> chosen = parseSources(connect.sources);
    IssuedOAuthToken state = issueOAuthToken(
        connect.familyId, connect.memberName, chosen, "callback",
        30 * 60_000L);
    return "https://accounts.google.com/o/oauth2/v2/auth"
        + "?client_id=" + enc(clientId)
        + "&redirect_uri=" + enc(redirectUri)
        + "&response_type=code"
        + "&scope=" + enc(scopesFor(chosen))
        + "&access_type=offline"
        // select_account lets the next family member pick THEIR
        // Google account instead of silently reusing the last one.
        + "&prompt=" + enc("consent select_account")
        + "&state=" + enc(state.rawToken());
  }

  private record IssuedOAuthToken(String rawToken, long expiresAtMillis) {}

  private IssuedOAuthToken issueOAuthToken(
      UUID familyId, String memberName, List<String> sources,
      String purpose, long ttlMillis) {
    byte[] raw = new byte[32];
    new SecureRandom().nextBytes(raw);
    String token = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(raw);
    OAuthStateToken row = new OAuthStateToken();
    row.tokenHash = FamilyAccessService.sha256Hex(token);
    row.familyId = familyId;
    row.memberName = memberName;
    row.sources = String.join(",", sources);
    row.purpose = purpose;
    row.expiresAtMillis = System.currentTimeMillis() + ttlMillis;
    oauthTokens.save(row);
    return new IssuedOAuthToken(token, row.expiresAtMillis);
  }

  private OAuthStateToken consumeOAuthToken(String token, String purpose) {
    if (token == null || token.isBlank()) return null;
    OAuthStateToken row = oauthTokens
        .findByTokenHash(FamilyAccessService.sha256Hex(token.trim()))
        .orElse(null);
    long now = System.currentTimeMillis();
    if (row == null || !purpose.equals(row.purpose)
        || row.usedAtMillis != null || row.expiresAtMillis < now) {
      return null;
    }
    row.usedAtMillis = now;
    return oauthTokens.save(row);
  }

  // Exact board-member spelling for a requested name, the first
  // member when none was requested, or null when the name is not a
  // board member (connections belong to members, not free text).
  private static String resolveMember(Family family, String member) {
    List<String> members = family.storedMembers();
    if (member == null || member.isBlank()) {
      return members.isEmpty() ? "Family" : members.get(0);
    }
    for (String name : members) {
      if (name.equalsIgnoreCase(member.trim())) return name;
    }
    return null;
  }

  // Step 2: Google redirects back with ?code&state. Exchange the code,
  // store the refresh token on that member's connection, bounce back.
  public String callbackRedirect(String code, String state, String error) {
    if (!configured()) throw notConfigured();
    // Carry the family id back to the frontend (when state has one) so
    // it can land on that board even when consent started on the old
    // family-deadline-board domain and this redirect lands on
    // snapnudge.vercel.app, where localStorage has no saved family yet.
    OAuthStateToken callback = consumeOAuthToken(state, "callback");
    String returnedFamilyId = callback == null ? null
        : callback.familyId.toString();
    if (callback == null || error != null || code == null
        || code.isBlank()) {
      return redirectFrontend("error", returnedFamilyId);
    }
    try {
      List<String> chosen = parseSources(callback.sources);
      if (chosen.isEmpty()) chosen = ALL_SOURCES;
      Family family = families.findById(callback.familyId).orElseThrow();
      String memberName = resolveMember(family, callback.memberName);
      if (memberName == null) memberName = resolveMember(family, null);
      JsonNode token = postForm("https://oauth2.googleapis.com/token", Map.of(
          "code", code,
          "client_id", clientId,
          "client_secret", clientSecret,
          "redirect_uri", redirectUri,
          "grant_type", "authorization_code"));
      String refreshToken = token.path("refresh_token").asString("");
      if (refreshToken.isBlank()) {
        // prompt=consent should always yield one; without it we cannot
        // sync later, so treat as a failed connect.
        log.warn("Google callback returned no refresh token");
        return redirectFrontend("error", returnedFamilyId);
      }
      // Prefer the scopes Google says were actually granted; fall back
      // to what was requested in state.
      List<String> granted = sourcesFromScopes(token.path("scope").asString(""));
      List<String> sources = granted.isEmpty() ? chosen : granted;
      String account = googleAccount(
          token.path("access_token").asString(""), sources);
      // Migrate any legacy family token first so it cannot be
      // overwritten or double-synced alongside the new row.
      googleConnectionService.migrateLegacy(family);
      // Same Google account already connected (maybe under another
      // member): reuse that row and relabel it, never double-sync.
      GoogleConnection conn = account == null ? null : googleConnections
          .findByFamilyIdAndGoogleAccountIgnoreCase(family.id, account)
          .orElse(null);
      if (conn == null) {
        conn = googleConnections
            .findByFamilyIdAndMemberNameIgnoreCase(family.id, memberName)
            .orElseGet(GoogleConnection::new);
      } else if (!conn.memberName.equalsIgnoreCase(memberName)) {
        // Relabelling this account to the connecting member: drop
        // any other connection that member already had.
        GoogleConnection existing = conn;
        googleConnections
            .findByFamilyIdAndMemberNameIgnoreCase(family.id, memberName)
            .filter(other -> !other.id.equals(existing.id))
            .ifPresent(googleConnectionService::disconnect);
      }
      String oldToken = conn.refreshToken;
      conn.familyId = family.id;
      conn.memberName = memberName;
      if (account != null) conn.googleAccount = account;
      conn.refreshToken = refreshToken;
      conn.sources = String.join(",", sources);
      googleConnections.save(conn);
      if (oldToken != null && !oldToken.isBlank()
          && !oldToken.equals(refreshToken)) {
        googleConnectionService.revokeToken(oldToken);
      }
      return redirectFrontend("connected", family.id.toString(),
          createHomeHandoff(family.id));
    } catch (Exception e) {
      log.warn("Google callback failed: {}", e.getMessage());
      return redirectFrontend("error", returnedFamilyId);
    }
  }

  // Which Google account just connected, best-effort from the
  // granted scopes alone (no extra identity scope): Gmail profile
  // email, else the primary calendar id (usually the email).
  private String googleAccount(String accessToken, List<String> sources) {
    if (accessToken == null || accessToken.isBlank()) return null;
    try {
      if (sources.contains("gmail")) {
        String email = getJson(
            "https://gmail.googleapis.com/gmail/v1/users/me/profile",
            accessToken).path("emailAddress").asString("");
        if (!email.isBlank()) return email.trim().toLowerCase(Locale.ROOT);
      }
      if (sources.contains("calendar")) {
        String id = getJson(
            "https://www.googleapis.com/calendar/v3/calendars/primary",
            accessToken).path("id").asString("");
        if (!id.isBlank()) return id.trim().toLowerCase(Locale.ROOT);
      }
    } catch (Exception e) {
      log.warn("Google account lookup failed: {}", e.getMessage());
    }
    return null;
  }

  // Step 3: read every member connection's selected sources,
  // extract proposals, return unsaved (deduped across members, so
  // the same school mail in two inboxes lands once). Optional body:
  // {people, sources, memberName|connectionId to sync just one}.
  // Without sources, each connection's granted sources are used.
  public GoogleSyncResponse sync(UUID familyId, GoogleSyncRequest request) {
    access.require(familyId);
    if (!configured()) throw notConfigured();
    Family family = families.findById(familyId).orElse(null);
    if (family == null) throw error(HttpStatus.NOT_FOUND, "Unknown family");
    List<GoogleConnection> conns = selectConnections(family, request);
    if (conns.isEmpty()) {
      throw error(HttpStatus.BAD_REQUEST, "Google not connected for this family");
    }
    List<String> people = people(
        request == null ? null : request.people(), family);
    List<String> requested = bodySources(request);
    if (requested != null && requested.isEmpty()) {
      throw error(HttpStatus.BAD_REQUEST, "Pick Gmail, Calendar, or both");
    }
    try {
      reminders.cleanupPastClutter(familyId);
      Set<String> known = boardKeys(familyId);
      List<Map<String, Object>> proposals = new ArrayList<>();
      Map<String, Object> counts = new LinkedHashMap<>();
      boolean anyGranted = false;
      for (GoogleConnection conn : conns) {
        List<String> selected = selectedFor(conn, requested);
        if (selected.isEmpty()) continue;
        anyGranted = true;
        try {
          SyncOutcome outcome = fetchProposals(family, conn, selected,
              people, known, false);
          for (Map<String, Object> proposal : outcome.proposals()) {
            Set<String> keys = dedupeKeys(str(proposal.get("title")),
                str(proposal.get("date")), str(proposal.get("time")),
                str(proposal.get("location")), str(proposal.get("person")),
                str(proposal.get("category")));
            if (!str(proposal.get("title")).isBlank()
                && !str(proposal.get("date")).isBlank()
                && keys.stream().anyMatch(known::contains)) {
              continue; // same item from another member's account
            }
            known.addAll(keys);
            proposals.add(proposal);
          }
          mergeCounts(counts, outcome.counts());
        } catch (Exception e) {
          // One member's expired token never blocks the others.
          log.warn("Google sync failed for member {}: {}",
              conn.memberName, e.getMessage());
        }
      }
      if (!anyGranted) {
        throw error(HttpStatus.BAD_REQUEST,
            "Reconnect to grant the selected source");
      }
      log.info("Google sync family={} members={} counts={} proposals={}",
          familyId, conns.size(), counts, proposals.size());
      return new GoogleSyncResponse(proposals, toSourceCounts(counts));
    } catch (ApiException e) {
      throw e;
    } catch (Exception e) {
      log.warn("Google sync failed: {}", e.getMessage());
      throw error(HttpStatus.SERVICE_UNAVAILABLE, "Google sync failed");
    }
  }

  // Connections to sync: all of them, or just the one named by
  // connectionId / memberName in the body.
  private List<GoogleConnection> selectConnections(
      Family family, GoogleSyncRequest request) {
    return selectConnections(family,
        request == null ? null : request.connectionId(),
        request == null ? null : request.memberName());
  }

  private List<GoogleConnection> selectConnections(
      Family family, GoogleDisconnectRequest request) {
    return selectConnections(family,
        request == null ? null : request.connectionId(),
        request == null ? null : request.memberName());
  }

  private List<GoogleConnection> selectConnections(
      Family family, UUID connectionId, String memberName) {
    List<GoogleConnection> conns =
        googleConnectionService.connectionsFor(family);
    if (connectionId == null
        && (memberName == null || memberName.isBlank())) return conns;
    return conns.stream().filter(conn ->
        conn.id.equals(connectionId)
            || (memberName != null
                && conn.memberName.equalsIgnoreCase(memberName.trim())))
        .toList();
  }

  // Sources to read for one connection: requested ∩ granted (never
  // fetch a source that member did not grant at connect time).
  private static List<String> selectedFor(GoogleConnection conn,
                                          List<String> requested) {
    List<String> granted = conn.sourceList();
    if (granted.isEmpty()) granted = ALL_SOURCES;
    if (requested == null) return granted;
    List<String> selected = new ArrayList<>(requested);
    selected.retainAll(granted);
    return selected;
  }

  @SuppressWarnings("unchecked")
  private static void mergeCounts(Map<String, Object> into,
                                  Map<String, Object> from) {
    from.forEach((source, value) -> {
      Map<String, Object> add = (Map<String, Object>) value;
      Map<String, Object> cur = (Map<String, Object>) into.computeIfAbsent(
          source, k -> new LinkedHashMap<>(Map.of(
              "found", 0, "kept", 0, "skipped", 0,
              "reasons", new LinkedHashMap<String, Integer>())));
      for (String key : List.of("found", "kept", "skipped")) {
        cur.put(key, ((Number) cur.get(key)).intValue()
            + ((Number) add.getOrDefault(key, 0)).intValue());
      }
      Map<String, Integer> reasons =
          (Map<String, Integer>) cur.get("reasons");
      ((Map<String, Integer>) add.getOrDefault("reasons", Map.of()))
          .forEach((reason, n) -> reasons.merge(reason, n, Integer::sum));
    });
  }

  // A phone's Sync now / on-open auto-sync saves its items itself, so
  // it reports back how many it actually added — totals per source
  // plus a per-connection breakdown ({connections: [{connectionId,
  // gmailAdded, calendarAdded}]}) so each member's row shows their
  // own last sync. Stamped server-side so Settings tells the same
  // story on every phone, hourly job included.
  public GoogleSyncResultResponse syncResult(
      UUID familyId, GoogleSyncResultRequest request) {
    access.require(familyId);
    Family family = families.findById(familyId).orElse(null);
    if (family == null) throw error(HttpStatus.NOT_FOUND, "Unknown family");
    Integer gmailAdded = addedCount(
        request == null ? null : request.gmailAdded());
    Integer calendarAdded = addedCount(
        request == null ? null : request.calendarAdded());
    if (gmailAdded == null && calendarAdded == null) {
      throw error(HttpStatus.BAD_REQUEST, "Nothing synced");
    }
    if (request != null && request.connections() != null) {
      List<GoogleConnection> conns =
          googleConnectionService.connectionsFor(family);
      for (var row : request.connections()) {
        if (row == null || row.connectionId() == null) continue;
        for (GoogleConnection conn : conns) {
          if (conn.id.equals(row.connectionId())) {
            recordLastSync(conn, addedCount(row.gmailAdded()),
                addedCount(row.calendarAdded()));
          }
        }
      }
    }
    recordLastSync(family, gmailAdded, calendarAdded);
    return new GoogleSyncResultResponse(family.googleLastSyncAtMillis);
  }

  private static Integer addedCount(Integer value) {
    return value == null ? null : Math.max(0, value);
  }

  private void recordLastSync(Family family, Integer gmailAdded,
                              Integer calendarAdded) {
    family.googleLastSyncAtMillis = System.currentTimeMillis();
    family.googleLastGmailAdded = gmailAdded;
    family.googleLastCalendarAdded = calendarAdded;
    families.save(family);
  }

  private void recordLastSync(GoogleConnection conn, Integer gmailAdded,
                              Integer calendarAdded) {
    conn.lastSyncAtMillis = System.currentTimeMillis();
    conn.lastGmailAdded = gmailAdded;
    conn.lastCalendarAdded = calendarAdded;
    googleConnections.save(conn);
  }

  private record SyncOutcome(List<Map<String, Object>> proposals,
                             Map<String, Object> counts) {}

  // Shared fetch + extract for the sync endpoint and the hourly job.
  // Quota rules (photo reads share the free Gemini quota and win):
  // Gmail messages already extracted on an earlier sync are skipped
  // by message id before any AI call, at most
  // MAX_GMAIL_EXTRACT_PER_SYNC new ones extract per sync, and the
  // first AI-busy failure stops Gmail extraction for this run (those
  // messages stay unseen and retry next sync). Calendar events are
  // parsed directly with no AI call, deduped against the board.
  private SyncOutcome fetchProposals(Family family, GoogleConnection conn,
                                     List<String> selected,
                                     List<String> people,
                                     Set<String> knownKeys,
                                     boolean background) throws Exception {
    String today = LocalDate.now().toString();
    String accessToken = refreshAccessToken(conn.refreshToken);
    List<Map<String, Object>> proposals = new ArrayList<>();
    Map<String, Object> counts = new LinkedHashMap<>();
    for (String source : ALL_SOURCES) {
      if (!selected.contains(source)) continue;
      int kept = 0;
      int found = 0;
      Map<String, Integer> reasons = new LinkedHashMap<>();
      if ("gmail".equals(source)) {
        List<String> ids = gmailMessageIds(accessToken);
        found = ids.size();
        Set<String> seen = conn.seenGmailIds();
        boolean seenReset = !seen.contains(SEEN_RESET_MARKER);
        if (seenReset) seen = Set.of();
        List<String> fresh = new ArrayList<>();
        for (String id : ids) {
          if (seen.contains(id)) reasons.merge("duplicate", 1, Integer::sum);
          else fresh.add(id);
        }
        // Oldest new mail first, so capped-out messages are the
        // newest ones and stay in the next sync's window.
        java.util.Collections.reverse(fresh);
        int extracted = 0;
        List<String> processed = new ArrayList<>();
        if (seenReset) processed.add(SEEN_RESET_MARKER);
        // Fetch fresh bodies once. Earned dollar cash/rewards
        // (Kohl's Cash) is parsed deterministically first — no AI,
        // no quota, and no expiry date in the email cannot drop it —
        // so it lands even when the AI extraction cap is full.
        Map<String, String> texts = new LinkedHashMap<>();
        for (String id : fresh) texts.put(id, gmailText(accessToken, id));
        for (Map.Entry<String, String> e : texts.entrySet()) {
          Map<String, Object> cash = earnedCashDraft(e.getValue(), today);
          if (cash == null) continue;
          String reason = addDraft(proposals, cash, source, today, people);
          processed.add(e.getKey());
          if ("kept".equals(reason)) kept++;
          else reasons.merge(reason, 1, Integer::sum);
        }
        for (String id : fresh) {
          if (processed.contains(id)) continue;
          if (extracted >= MAX_GMAIL_EXTRACT_PER_SYNC) {
            reasons.merge("deferred", 1, Integer::sum);
            continue;
          }
          String text = texts.get(id);
          extracted++;
          String reason = addProposal(proposals, text, source, today,
              people, background);
          if ("aiFailed".equals(reason)) {
            // AI busy/unavailable: stop here instead of hammering it
            // with every remaining message. This and the rest stay
            // unseen, so the next sync retries them.
            reasons.merge("aiBusy", 1, Integer::sum);
            int remaining = (int) fresh.stream()
                .filter(fid -> !processed.contains(fid) && !fid.equals(id))
                .count();
            if (remaining > 0) reasons.merge("deferred", remaining, Integer::sum);
            break;
          }
          processed.add(id);
          if ("kept".equals(reason)) kept++;
          else reasons.merge(reason, 1, Integer::sum);
        }
        if (!processed.isEmpty()) {
          conn.rememberGmailIds(processed, MAX_SEEN_GMAIL_IDS);
          googleConnections.save(conn);
        }
      } else {
        List<String> texts = calendarTexts(accessToken);
        found = texts.size();
        for (String text : texts) {
          if (knownKeys.contains(calendarKey(text))) {
            reasons.merge("duplicate", 1, Integer::sum);
            continue;
          }
          if (kept >= MAX_CALENDAR_PER_SYNC) {
            reasons.merge("deferred", 1, Integer::sum);
            continue;
          }
          String reason = addDraft(proposals, calendarDraft(text, people),
              source, today, people);
          if ("kept".equals(reason)) kept++;
          else reasons.merge(reason, 1, Integer::sum);
        }
      }
      Map<String, Object> sourceCounts = new LinkedHashMap<>();
      sourceCounts.put("found", found);
      sourceCounts.put("kept", kept);
      sourceCounts.put("skipped", found - kept);
      sourceCounts.put("reasons", reasons);
      counts.put(source, sourceCounts);
    }
    // Tag whose account each proposal came from (Settings counts,
    // per-member last-sync). A member's own calendar event with no
    // named person is theirs, not Everyone's.
    for (Map<String, Object> proposal : proposals) {
      proposal.put("memberName", conn.memberName);
      proposal.put("connectionId", conn.id.toString());
      if ("calendar".equals(proposal.get("source"))
          && "Everyone".equals(str(proposal.get("person")))) {
        proposal.put("person", conn.memberName);
      }
    }
    return new SyncOutcome(proposals, counts);
  }

  // Dedupe keys for everything already on the board.
  private Set<String> boardKeys(UUID familyId) {
    Set<String> keys = new HashSet<>();
    for (BoardItem item : items.findByFamilyIdOrderByDateAscTimeAsc(familyId)) {
      keys.addAll(dedupeKeys(item.title,
          item.date == null ? "" : item.date.toString(),
          item.time == null ? "" : item.time.toString(), item.location,
          item.person, item.category));
    }
    return keys;
  }

  // Hourly server-side sync for every member connection, so new
  // mail / calendar items land on the board — and push a
  // notification — even when nobody opens the app. Same rules as
  // the on-open auto-sync: title+valid-date items auto-save,
  // duplicates (already on the board, or the same item from two
  // members' accounts) are skipped, dateless extractions are left
  // for a manual Sync now confirm card. One member's failure
  // (expired token, Google hiccup) never blocks the others. Note
  // the free Render tier sleeps when idle; the keep-warm ping keeps
  // this running, otherwise it catches up on the next wake.
  @Scheduled(fixedRate = 3_600_000, initialDelay = 180_000)
  public void scheduledSync() {
    if (!configured()) return;
    // Migrate legacy family tokens, then sync every family that has
    // at least one member connection.
    for (Family family : families.findByGoogleRefreshTokenIsNotNull()) {
      googleConnectionService.migrateLegacy(family);
    }
    Set<UUID> familyIds = new HashSet<>();
    for (GoogleConnection conn : googleConnections.findByRefreshTokenIsNotNull()) {
      if (conn.isConnected()) familyIds.add(conn.familyId);
    }
    for (UUID familyId : familyIds) {
      families.findById(familyId).ifPresent(family -> {
        try {
          syncFamilyServerSide(family);
        } catch (Exception e) {
          log.warn("Hourly Google sync failed for family {}: {}",
              family.id, e.getMessage());
        }
      });
    }
  }

  private void syncFamilyServerSide(Family family) throws Exception {
    reminders.cleanupPastClutter(family.id);
    List<String> people = people(null, family);
    Set<String> seen = boardKeys(family.id);
    List<BoardItem> added = new ArrayList<>();
    int gmailAdded = 0;
    int calendarAdded = 0;
    boolean gmailSynced = false;
    boolean calendarSynced = false;
    Map<String, Object> counts = new LinkedHashMap<>();
    for (GoogleConnection conn :
        googleConnectionService.connectionsFor(family)) {
      List<String> selected = selectedFor(conn, null);
      int connGmail = 0;
      int connCalendar = 0;
      try {
        // Background: yields AI quota to photo reads (see
        // ExtractionService); deferred mail retries next hour.
        SyncOutcome outcome =
            fetchProposals(family, conn, selected, people, seen, true);
        mergeCounts(counts, outcome.counts());
        for (Map<String, Object> proposal : outcome.proposals()) {
          BoardItem item = toBoardItem(family, proposal, people);
          if (item == null) continue;
          Set<String> keys = dedupeKeys(item.title, item.date.toString(),
              item.time == null ? "" : item.time.toString(), item.location,
              item.person, item.category);
          if (keys.stream().anyMatch(seen::contains)) continue;
          seen.addAll(keys);
          added.add(items.save(item));
          if ("gmail".equals(item.source)) connGmail++;
          else if ("calendar".equals(item.source)) connCalendar++;
        }
      } catch (Exception e) {
        log.warn("Hourly Google sync failed for member {}: {}",
            conn.memberName, e.getMessage());
        continue;
      }
      gmailAdded += connGmail;
      calendarAdded += connCalendar;
      gmailSynced |= selected.contains("gmail");
      calendarSynced |= selected.contains("calendar");
      recordLastSync(conn,
          selected.contains("gmail") ? connGmail : null,
          selected.contains("calendar") ? connCalendar : null);
    }
    recordLastSync(family,
        gmailSynced ? gmailAdded : null,
        calendarSynced ? calendarAdded : null);
    log.info("Hourly Google sync family={} counts={} added={}",
        family.id, counts, added.size());
    if (!added.isEmpty()) {
      String title = added.size() == 1
          ? "New on your SnapNudge board"
          : added.size() + " new items on your SnapNudge board";
      StringBuilder body = new StringBuilder();
      for (BoardItem item : added) {
        if (body.length() > 0) body.append("; ");
        body.append(item.title).append(" — ")
            .append(item.date.format(PUSH_DATE_FMT));
        if (body.length() > 180) break;
      }
      push.sendToFamily(family.id, title, body.toString(),
          "https://snapnudge.vercel.app/");
    }
  }

  // Proposal -> board item, mirroring the frontend auto-save mapping.
  // Null when title/date are missing or invalid (confirm-card material,
  // never auto-saved).
  static BoardItem toBoardItem(Family family, Map<String, Object> proposal,
                                List<String> people) {
    String title = str(proposal.get("title"));
    LocalDate date;
    try {
      date = LocalDate.parse(str(proposal.get("date")));
    } catch (Exception e) {
      return null;
    }
    if (title.isBlank()) return null;
    BoardItem item = new BoardItem();
    item.familyId = family.id;
    item.title = title;
    String person = str(proposal.get("person"));
    item.person = people.contains(person) ? person : "Everyone";
    String category = str(proposal.get("category"));
    item.category = CATEGORIES.contains(category) ? category : "other";
    item.date = date;
    item.time = parseTime(str(proposal.get("time")));
    item.location = blankToNull(str(proposal.get("location")));
    item.amount = blankToNull(str(proposal.get("amount")));
    item.actionNeeded = blankToNull(str(proposal.get("actionNeeded")));
    item.hosts = blankToNull(str(proposal.get("hosts")));
    // A named person's event assigns to them, not Everyone.
    item.assignedTo = item.person;
    item.done = false;
    item.sourceText = blankToNull(str(proposal.get("sourceText")));
    item.source = blankToNull(str(proposal.get("source")));
    item.sourceMember = item.source == null
        ? null : blankToNull(str(proposal.get("memberName")));
    if (proposal.get("confidence") instanceof Number n) {
      item.confidence = n.doubleValue();
    }
    return item;
  }

  // Same dedupe keys as the frontend: normalized title + date, plus
  // date + time + street/ZIP so a Calendar event and a Gmail
  // reminder for the same appointment (different titles) land once.
  // Also date + time + person + appointment kind (dental/medical/…)
  // so "Appointment with Example Dentist, D.D.S." and "dental
  // appointment for Member One" at the same time land once even when
  // only one copy carries the address.
  static Set<String> dedupeKeys(String title, String date,
                                String time, String location,
                                String person, String category) {
    Set<String> keys = new HashSet<>();
    keys.add(dedupeKey(title, date));
    if (time == null || time.isBlank() || date == null || date.isBlank()) {
      return keys;
    }
    String hhmm = time.substring(0, Math.min(5, time.length()));
    String place = BoardItemService.placeKey(location);
    if (!place.isEmpty()) {
      keys.add("place|" + date + "|" + hhmm + "|" + place);
    }
    String kind = BoardItemService.appointmentKind(
        (title == null ? "" : title) + " "
            + (location == null ? "" : location) + " "
            + (category == null ? "" : category));
    String who = person == null ? "" : person.trim().toLowerCase(Locale.ROOT);
    if (!kind.isEmpty() && !who.isEmpty() && !"everyone".equals(who)) {
      keys.add("appt|" + date + "|" + hhmm + "|" + who + "|" + kind);
    }
    return keys;
  }

  private static String dedupeKey(String title, String date) {
    String normalized = (title == null ? "" : title)
        .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    return normalized + "|" + (date == null ? "" : date);
  }

  // Dedupe key from a raw calendar text ("Calendar event: X\nStarts:
  // 2026-12-22T12:20:00-06:00...") so already-saved events can skip
  // extraction. Empty when unparseable (then extraction decides).
  private static String calendarKey(String text) {
    if (text == null || !text.startsWith("Calendar event: ")) return "";
    String[] lines = text.split("\n", 3);
    if (lines.length < 2 || !lines[1].startsWith("Starts: ")) return "";
    String start = lines[1].substring("Starts: ".length()).trim();
    if (start.length() < 10) return "";
    return dedupeKey(lines[0].substring("Calendar event: ".length()),
        start.substring(0, 10));
  }

  private static LocalTime parseTime(String raw) {
    try {
      return raw == null || raw.isBlank() ? null : LocalTime.parse(raw.trim());
    } catch (Exception e) {
      return null;
    }
  }

  private static String str(Object value) {
    return value == null ? "" : String.valueOf(value).trim();
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  // Disconnect (Settings): body {connectionId|memberName} removes
  // only that member's connection (revoke best-effort); no body
  // removes every connection (older app versions). Other members
  // keep syncing either way. Works even if the OAuth env vars were
  // removed after connecting.
  public GoogleDisconnectResponse disconnect(
      UUID familyId, GoogleDisconnectRequest request) {
    access.require(familyId);
    Family family = families.findById(familyId).orElse(null);
    if (family == null) throw error(HttpStatus.NOT_FOUND, "Unknown family");
    List<GoogleConnection> targets = selectConnections(family, request);
    for (GoogleConnection conn : targets) {
      googleConnectionService.disconnect(conn);
    }
    List<GoogleConnection> remaining =
        googleConnectionService.connectionsFor(family);
    if (remaining.isEmpty()) {
      family.googleLastSyncAtMillis = null;
      family.googleLastGmailAdded = null;
      family.googleLastCalendarAdded = null;
      families.save(family);
    }
    return new GoogleDisconnectResponse(
        !remaining.isEmpty(),
        targets.stream().map(conn -> conn.memberName).toList());
  }

  // Returns true when the item was kept as a proposal. Strictly
  // today/future dates only (no past grace — yesterday's sale under
  // "Today" is exactly what families complained about). Gmail is
  // meaningful-only: dateless, non-actionable, promo/sale/newsletter
  // and under-40%-coupon extractions are dropped here even if the AI
  // kept them. Calendar dateless items still surface as confirm cards.
  private String addProposal(List<Map<String, Object>> proposals, String text,
                             String source, String today, List<String> people,
                             boolean background) {
    if (text == null || text.isBlank()) return "empty";
    boolean gmail = "gmail".equals(source);
    Map<String, Object> draft =
        extraction.extractTextDraft(text, today, people, gmail, background);
    // Earned cash/rewards with no expiry in the email: the AI is told
    // to drop dateless mail, so parse it deterministically instead.
    // Prefer the AI draft only when it found a real future expiry.
    if (gmail) {
      Map<String, Object> cash = earnedCashDraft(text, today);
      if (cash != null && (draft == null
          || str(draft.get("title")).isBlank()
          || !todayOrFutureDate(draft.get("date"), today, true))) {
        return addDraft(proposals, cash, source, today, people);
      }
    }
    if (draft == null) return "aiFailed";
    return addDraft(proposals, draft, source, today, people);
  }

  // Earned dollar cash/rewards parsed straight from the email, no AI:
  // "You earned $15.00 store cash on order #..." has no expiry date
  // in the body (it lives in the store app), so the old date-required
  // filter dropped a real coupon while store-credit promos showed.
  // Keep it with a check-by date of earned + 14 days (not a claimed
  // expiry — the action says to check the app); if that already
  // passed but the cash was earned within 21 days, check in 2 days.
  // Store/member/promotional credit (Fabletics-style) never counts.
  static Map<String, Object> earnedCashDraft(String text, String today) {
    if (text == null || text.isBlank()) return null;
    String all = text.toLowerCase(Locale.ROOT);
    if (all.matches(".*(fabletics|store credit|member credit|vip credit"
        + "|promotional credit|bonus credit|unused credit).*")) {
      return null;
    }
    java.util.regex.Matcher m = java.util.regex.Pattern.compile(
        "(?i)earned\\s+\\$(\\d+(?:\\.\\d{1,2})?)\\s+"
            + "([A-Za-z][A-Za-z'\\u2019 .-]{0,30}?\\b(?:Cash|Rewards?))\\b")
        .matcher(text);
    if (!m.find()) return null;
    String amount = m.group(1).replaceAll("\\.00$", "");
    String name = m.group(2).trim().replaceAll("\\s+", " ");
    LocalDate todayDate;
    try {
      todayDate = LocalDate.parse(today);
    } catch (Exception e) {
      todayDate = LocalDate.now();
    }
    LocalDate earned = emailDate(text);
    if (earned == null) earned = todayDate;
    if (earned.isBefore(todayDate.minusDays(21))) return null;
    LocalDate checkBy = earned.plusDays(14);
    if (!checkBy.isAfter(todayDate)) checkBy = todayDate.plusDays(2);
    Map<String, Object> draft = new LinkedHashMap<>();
    draft.put("title", "$" + amount + " " + name);
    draft.put("person", "Everyone");
    draft.put("hosts", "");
    draft.put("category", "coupon");
    draft.put("date", checkBy.toString());
    draft.put("time", "");
    draft.put("location", "");
    draft.put("amount", "$" + amount);
    draft.put("actionNeeded",
        "Check expiry in the store app — expiry was not in the email");
    draft.put("sourceText", "Earned $" + m.group(1) + " " + name
        + " | expiry not in email, check by " + checkBy);
    draft.put("confidence", 0.95);
    return draft;
  }

  // The email's own Date header (when cash was earned), or null.
  private static LocalDate emailDate(String text) {
    java.util.regex.Matcher m = java.util.regex.Pattern.compile(
        "(?m)^Date:\\s*(.+)$").matcher(text);
    if (!m.find()) return null;
    String raw = m.group(1).trim();
    try {
      return java.time.ZonedDateTime.parse(raw,
          DateTimeFormatter.RFC_1123_DATE_TIME).toLocalDate();
    } catch (Exception ignored) {
      // Fall through to ISO-ish dates.
    }
    java.util.regex.Matcher iso = java.util.regex.Pattern.compile(
        "(\\d{4}-\\d{2}-\\d{2})").matcher(raw);
    if (iso.find()) {
      try {
        return LocalDate.parse(iso.group(1));
      } catch (Exception ignored) {
        return null;
      }
    }
    return null;
  }

  private String addDraft(List<Map<String, Object>> proposals,
                          Map<String, Object> draft, String source,
                          String today, List<String> people) {
    boolean gmail = "gmail".equals(source);
    if (draft == null) return "empty";
    if (str(draft.get("title")).isBlank()) return "notMeaningful";
    if (!todayOrFutureDate(draft.get("date"), today, gmail)) {
      return str(draft.get("date")).isBlank() ? "noDate" : "pastDate";
    }
    if (gmail && !meaningfulGmail(draft, people)) return "filtered";
    Map<String, Object> proposal = new LinkedHashMap<>(draft);
    proposal.put("source", source);
    proposals.add(proposal);
    return "kept";
  }

  // Calendar events are already structured (summary/start/location),
  // so they are parsed directly — no Gemini call, no quota spent.
  // Person is a member named in the title/description, else Everyone
  // (never guessed), same rule as AI extraction.
  static Map<String, Object> calendarDraft(String text, List<String> people) {
    if (text == null || !text.startsWith("Calendar event: ")) return null;
    String[] lines = text.split("\n", 4);
    String title = lines[0].substring("Calendar event: ".length()).trim();
    String start = lines.length > 1 && lines[1].startsWith("Starts: ")
        ? lines[1].substring("Starts: ".length()).trim() : "";
    String location = lines.length > 2 && lines[2].startsWith("Location: ")
        ? lines[2].substring("Location: ".length()).trim() : "";
    String description = lines.length > 3 ? lines[3].trim() : "";
    if (title.isBlank() || start.length() < 10) return null;
    String hosts = "";
    java.util.regex.Matcher hostMatcher = java.util.regex.Pattern.compile(
        "(?i)\\b(?:invited by|hosted by|organized by|organised by|"
            + "presented by|hosts?)\\s*[:\\-]?\\s*([^\\n|.;]+)")
        .matcher(description);
    if (hostMatcher.find()) {
      hosts = hostMatcher.group(1).trim()
          .replaceAll("(?i)\\s+(on|at|venue|date|time|rsvp|please)\\b.*$", "")
          .replaceAll("[,.;:]+$", "").trim();
    }
    // Title subject first; hosts alone never become the person.
    String person = "Everyone";
    String titleLower = title.toLowerCase(Locale.ROOT);
    String descLower = description.toLowerCase(Locale.ROOT);
    if (!hosts.isBlank()) {
      descLower = descLower.replace(hosts.toLowerCase(Locale.ROOT), " ");
    }
    for (String name : people) {
      if (name != null && !name.isBlank()
          && !"Everyone".equalsIgnoreCase(name)
          && titleLower.contains(name.toLowerCase(Locale.ROOT))) {
        person = name;
        break;
      }
    }
    if ("Everyone".equals(person)) {
      String found = null;
      int mentions = 0;
      for (String name : people) {
        if (name != null && !name.isBlank()
            && !"Everyone".equalsIgnoreCase(name)
            && descLower.contains(name.toLowerCase(Locale.ROOT))) {
          found = name;
          mentions++;
        }
      }
      if (mentions == 1) person = found;
    }
    Map<String, Object> draft = new LinkedHashMap<>();
    draft.put("title", title);
    draft.put("person", person);
    draft.put("hosts", hosts);
    draft.put("category", "event");
    draft.put("date", start.substring(0, 10));
    draft.put("time", start.length() >= 16 && start.charAt(10) == 'T'
        ? start.substring(11, 16) : "");
    draft.put("location", location);
    draft.put("amount", "");
    draft.put("actionNeeded", "");
    draft.put("sourceText", "Calendar event: " + title
        + (hosts.isBlank() ? "" : " | Hosted by " + hosts));
    draft.put("confidence", 0.9);
    return draft;
  }

  private static boolean todayOrFutureDate(Object rawDate, String today,
                                           boolean requireDate) {
    String date = rawDate == null ? "" : String.valueOf(rawDate).trim();
    if (date.isBlank()) return !requireDate;
    try {
      LocalDate parsed = LocalDate.parse(date);
      LocalDate now = LocalDate.parse(today);
      return !parsed.isBefore(now) && !parsed.isAfter(now.plusDays(366));
    } catch (Exception e) {
      return !requireDate;
    }
  }

  // Deterministic backstop behind the AI prompt: only dues, school
  // deadlines/forms, appointments, RSVP/sign-ups, deliveries needing
  // action, real coupons only (earned dollar cash/rewards, or a
  // coupon/code 40%+ / $-off with expiry; never store-credit promos),
  // and real applied-job interviews/action-required survive
  // Gmail sync. Job alerts, build/deployment mail, and trade
  // confirmations never do.
  static boolean meaningfulGmail(Map<String, Object> draft) {
    return meaningfulGmail(draft, List.of());
  }

  static boolean meaningfulGmail(Map<String, Object> draft,
                                 List<String> people) {
    String title = str(draft.get("title"));
    String category = str(draft.get("category")).toLowerCase(Locale.ROOT);
    String action = str(draft.get("actionNeeded"));
    String original = title + " " + action + " " + str(draft.get("hosts"))
        + " " + str(draft.get("sourceText"))
        + " " + str(draft.get("location")) + " " + str(draft.get("amount"));
    String all = original.toLowerCase(Locale.ROOT);
    if (title.isBlank()) return false;
    boolean core = List.of("bill", "school", "appointment", "signup", "event")
        .contains(category);
    if (action.isBlank() && !core && !"coupon".equals(category)) return false;
    // Never: store/member/promotional credit promos (Fabletics-style
    // "unused store credit"), whatever category the AI filed them in.
    if (all.matches(".*(fabletics|store credit|member credit|vip credit"
        + "|promotional credit|bonus credit|unused credit).*")) {
      return false;
    }
    if (draft.get("confidence") instanceof Number n && n.doubleValue() < 0.35) {
      return false;
    }
    // Never: sales/deals/promos/newsletters/greetings, any percent.
    // A 50%-off sale is still a sale, not a coupon.
    if (!core && !"coupon".equals(category)
        && all.matches(".*(newsletter|morning edition|daily edition"
        + "|happy holidays|holiday note|bus departure|free shipping"
        + "|shop now|shop the|new arrivals|sweaters?|\\bsale\\b|\\bdeals?\\b"
        + "|last day|ends today|check deals|review offer).*")) {
      return false;
    }
    // Core mail dressed as a sale still drops; "last day to return the
    // form" (school) and similar must survive.
    if (core && all.matches(".*(% off|shop now|free shipping|sweaters?).*")
        && !all.matches(".*(due|deadline|appointment|permission|form|rsvp"
        + "|sign|return|register|enroll).*")) {
      return false;
    }
    // Never: build/deployment/GitHub/Render/Vercel mail, trade
    // confirmations, or job alerts/opportunities/roles-closing.
    if (all.matches(".*(build (failed|failure|error)|deployment"
        + "|github notification|github\\.com|render\\.com|vercel"
        + "|pull request|trade confirmations?|brokerage statement"
        + "|order (executed|filled)|job alerts?|job opportunit"
        + "|job listings?|jobs for you|recommended jobs|new jobs"
        + "|roles closing|developer roles|closing fast|hiring now"
        + "|open roles|career opportunit|jobs matching"
        + "|job recommendations?).*")) {
      return false;
    }
    // Job mail survives ONLY as a real applied-job interview
    // scheduled/invitation or application action-required, with a
    // named company and a date (date already checked today/future).
    boolean jobRelated = all.matches(
        ".*(\\bjobs?\\b|interview|recruiter|\\bhiring\\b).*");
    if (jobRelated) {
      return realJobAction(all, original)
          && !str(draft.get("date")).isBlank();
    }
    // General organization announcements never auto-add: team or
    // committee selections, registrations/applications open to the
    // public or community, newsletters/bulletins/broadcasts. They
    // survive only when the mail is personal to this family — a named
    // member is registered/selected/invited, an RSVP addressed to
    // them, or a school/payment/appointment action for their child.
    // Bills, appointments, and real coupons are personal by nature
    // and are decided by their own rules below/above.
    if (!"bill".equals(category) && !"appointment".equals(category)
        && !"coupon".equals(category)
        && broadcastAnnouncement(all)
        && !personalToFamily(draft, all, original, people)) {
      return false;
    }
    // A generic "register / sign up by the deadline" for an
    // organization event is a broadcast, not a family sign-up, unless
    // the mail shows this family is already registered/invited.
    if (("signup".equals(category) || "event".equals(category))
        && all.matches(".*\\b(register|registration|sign[ -]?up|enroll"
            + "|enrolment|enrollment|applications?)\\b.*")
        && !personalToFamily(draft, all, original, people)) {
      return false;
    }
    java.util.regex.Matcher pct =
        java.util.regex.Pattern.compile("(\\d{1,3})\\s*%").matcher(all);
    int maxPct = -1;
    while (pct.find()) maxPct = Math.max(maxPct, Integer.parseInt(pct.group(1)));
    // Real coupons only, exactly two kinds:
    // 1. Earned dollar cash/rewards with an amount (Kohl's Cash $15)
    //    — real even with no expiry in the email (check-by date).
    //    "Credit" no longer counts: store credit is a promo.
    // 2. A coupon/promo code worth 40%+ or $-off WITH a stated
    //    expiry. A percent-off sale with no code is still a sale.
    if ("coupon".equals(category)) {
      boolean expiry = all.matches(
          ".*(expir|valid (until|through|thru)|use by|redeem by|check by).*");
      boolean dollarCash = all.matches(
          ".*(\\$\\s*\\d.*\\b(cash|rewards?)\\b"
              + "|\\b(cash|rewards?)\\b.*\\$\\s*\\d).*");
      boolean code = all.matches(
          ".*\\b(coupon|promo code|code\\s*[:#]?\\s*[a-z0-9]{3,})\\b.*");
      boolean dollarOff = all.matches(".*\\$\\s*\\d+\\s*off\\b.*");
      return dollarCash || (expiry && code && (maxPct >= 40 || dollarOff));
    }
    if (core) return true;
    // "other" for deliveries, plus bill/school/appointment wording the
    // AI filed under other.
    return all.matches(".*(delivery|delivered|arriving|package|payment due"
        + "|amount due|balance due|bill|tuition|permission slip|form due"
        + "|appointment|rsvp|deadline).*");
  }

  // Broadcast wording: selections, open registrations/applications,
  // community/public announcements, newsletters and bulletins.
  static boolean broadcastAnnouncement(String all) {
    return all.matches(".*(\\b(team|youth|committee|board|club) selections?\\b"
        + "|\\bselections? (are )?(open|announced|begin|start)\\b"
        + "|\\btryouts?\\b|\\bauditions? (are )?open\\b"
        + "|\\b(registration|applications?|enroll?ment|sign[ -]?ups?)"
        + " (is |are )?(now )?open\\b"
        + "|\\bnow (registering|accepting|enrolling)\\b"
        + "|\\bregister now\\b|\\bsign up now\\b"
        + "|\\bcall for (applications|nominations|volunteers|entries)\\b"
        + "|\\bnominations (are )?open\\b"
        + "|\\b(community|public|general) announcement\\b"
        + "|\\bannouncement\\b.*\\b(community|members|families|parents)\\b"
        + "|\\bnewsletter\\b|\\bbulletin\\b|\\bbroadcast\\b"
        + "|\\ball are welcome\\b|\\beveryone (is )?welcome\\b"
        + "|\\bopen to (the )?(public|community|all)\\b"
        + "|\\bspots (are )?available\\b|\\blimited spots\\b"
        + "|\\bjoin us for\\b|\\bupcoming events\\b"
        + "|\\bmonthly meeting\\b|\\bgeneral (meeting|announcement)\\b).*");
  }

  // Personal to this family: a named member is registered, selected,
  // invited or confirmed; an RSVP/invitation addressed to them; or a
  // school/payment/appointment action for their child/member. The
  // recipient merely being a member (person field) is not enough —
  // broadcasts land in a member's inbox too.
  static boolean personalToFamily(Map<String, Object> draft, String all,
                                  String original, List<String> people) {
    if (all.matches(".*(you (are|'re) invited|you have been (selected"
        + "|invited|registered|confirmed|accepted)"
        + "|your (registration|application|enrollment|appointment"
        + "|child|student|son|daughter|rsvp)\\b"
        + "|registration (is )?confirmed|you('re| are) registered"
        + "|invitation for you|rsvp (to|by|at)\\b.*\\bhost"
        + "|please rsvp|kindly rsvp"
        + "|permission slip|form due|please (sign|return)"
        + "|payment due|amount due|balance due|tuition due"
        + "|appointment (confirmed|reminder)|your appointment).*")) {
      return true;
    }
    List<String> members = new ArrayList<>();
    if (people != null) {
      for (String name : people) {
        if (name != null && !name.isBlank()
            && !"Everyone".equalsIgnoreCase(name.trim())) {
          members.add(name.trim());
        }
      }
    }
    String person = str(draft.get("person"));
    if (members.isEmpty() && !person.isBlank()
        && !"Everyone".equalsIgnoreCase(person)) {
      members.add(person);
    }
    for (String name : members) {
      String quoted = java.util.regex.Pattern.quote(
          name.toLowerCase(Locale.ROOT));
      // Named member as the subject of a personal state/action.
      if (all.matches(".*(?<![a-z])" + quoted + "(?:'s|’s)?"
          + " (is|has been|was|will be)? ?(registered|selected|invited"
          + "|confirmed|accepted|enrolled|scheduled|due)\\b.*")
          || all.matches(".*\\b(register|registered|selected|invited"
              + "|confirmed|enroll|enrolled|appointment|form"
              + "|permission slip|rsvp|sign up)"
              + " for (?<![a-z])" + quoted + "(?![a-z]).*")
          || all.matches(".*(?<![a-z])" + quoted + "(?:'s|’s)"
              + " (appointment|school|class|teacher|grade|team|practice"
              + "|recital|game|registration|form|deadline)\\b.*")) {
        return true;
      }
    }
    return false;
  }

  // Interview scheduled/invited, phone screen, assessment due, or
  // application action-required — plus a named company in the
  // original-case text ("Interview with Acme", "Acme interview").
  private static boolean realJobAction(String all, String original) {
    boolean action = all.matches(".*(interview (scheduled|invitation|invite|with"
        + "|confirmed)|invitation to interview|schedule (your|an) interview"
        + "|phone screen|onsite interview|assessment (due|invitation)"
        + "|complete (your|the) (application|assessment|questionnaire)"
        + "|application[^.]*action required"
        + "|action required[^.]*application).*");
    if (!action) return false;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile(
        "\\b(?:with|at|from|for)\\s+([A-Z][A-Za-z0-9&.-]+)"
        + "|\\b([A-Z][A-Za-z0-9&.-]+)\\s+(?:interview|assessment|application)\\b")
        .matcher(original);
    java.util.Set<String> generic = java.util.Set.of("Interview", "Application",
        "Action", "Required", "Schedule", "Your", "The", "Remote", "Developer",
        "Software", "Job", "Opportunity", "Roles", "Closing", "Fast", "Team",
        "Hiring", "Careers", "Indeed", "LinkedIn", "Phone", "Screen",
        "Assessment", "Complete", "Invitation");
    while (m.find()) {
      String company = m.group(1) != null ? m.group(1) : m.group(2);
      if (company != null && !generic.contains(company)) return true;
    }
    return false;
  }

  private String refreshAccessToken(String refreshToken) throws Exception {
    JsonNode token = postForm("https://oauth2.googleapis.com/token", Map.of(
        "client_id", clientId,
        "client_secret", clientSecret,
        "refresh_token", refreshToken,
        "grant_type", "refresh_token"));
    String accessToken = token.path("access_token").asString("");
    if (accessToken.isBlank()) throw new IllegalStateException("No access token");
    return accessToken;
  }

  // --- Gmail (read-only) ---

  // Message ids matching the meaningful-only query, newest first.
  // Bodies are fetched one by one only for unseen ids within the
  // per-sync extraction cap, so seen mail costs no Gmail fetch either.
  private List<String> gmailMessageIds(String accessToken) throws Exception {
    String listUrl = "https://gmail.googleapis.com/gmail/v1/users/me/messages"
        + "?maxResults=50&q=" + enc(GMAIL_QUERY);
    JsonNode list = getJson(listUrl, accessToken);
    List<String> ids = new ArrayList<>();
    for (JsonNode msg : list.path("messages")) {
      String id = msg.path("id").asString("");
      if (!id.isBlank()) ids.add(id);
    }
    return ids;
  }

  private String gmailText(String accessToken, String id) throws Exception {
    JsonNode full = getJson(
        "https://gmail.googleapis.com/gmail/v1/users/me/messages/" + enc(id)
            + "?format=full", accessToken);
    String subject = header(full, "Subject");
    String from = header(full, "From");
    String date = header(full, "Date");
    String bodyText = bodyText(full.path("payload"));
    if (bodyText.isBlank()) bodyText = full.path("snippet").asString("");
    return "Email subject: " + subject + "\nFrom: " + from
        + "\nDate: " + date + "\n\n" + truncate(bodyText, 4000);
  }

  private String header(JsonNode message, String name) {
    for (JsonNode h : message.path("payload").path("headers")) {
      if (name.equalsIgnoreCase(h.path("name").asString())) {
        return h.path("value").asString("");
      }
    }
    return "";
  }

  // First text/plain part, recursively; HTML-only mail (most bills and
  // school notices) falls back to tag-stripped text/html so dates and
  // amounts in the body are not lost to a short snippet.
  private String bodyText(JsonNode part) {
    String plain = bodyPart(part, "text/plain");
    if (!plain.isBlank()) return plain;
    String html = bodyPart(part, "text/html");
    return html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
        .replaceAll("(?i)<br\\s*/?>", "\n")
        .replaceAll("<[^>]+>", " ")
        .replace("&nbsp;", " ").replace("&amp;", "&")
        .replaceAll("[ \\t]+", " ").trim();
  }

  private String bodyPart(JsonNode part, String mime) {
    if (part == null || part.isMissingNode()) return "";
    if (mime.equals(part.path("mimeType").asString())) {
      String data = part.path("body").path("data").asString("");
      if (!data.isBlank()) {
        try {
          return new String(Base64.getUrlDecoder().decode(data), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ignored) {
          return "";
        }
      }
    }
    for (JsonNode child : part.path("parts")) {
      String text = bodyPart(child, mime);
      if (!text.isBlank()) return text;
    }
    return "";
  }

  // --- Calendar (read-only) ---

  // All upcoming events in the next 365 days, paginated (Google caps
  // maxResults at 2500; 250/page keeps each response small). Safety cap
  // 1000 events so one sync cannot run extraction forever; the frontend
  // dedupes against items already on the board.
  private List<String> calendarTexts(String accessToken) throws Exception {
    Instant now = Instant.now();
    String base = "https://www.googleapis.com/calendar/v3/calendars/primary/events"
        + "?timeMin=" + enc(now.toString())
        + "&timeMax=" + enc(now.plus(365, ChronoUnit.DAYS).toString())
        + "&maxResults=250&singleEvents=true&orderBy=startTime";
    List<String> texts = new ArrayList<>();
    String pageToken = "";
    while (texts.size() < 1000) {
      String url = base + (pageToken.isBlank() ? "" : "&pageToken=" + enc(pageToken));
      JsonNode list = getJson(url, accessToken);
      for (JsonNode event : list.path("items")) {
        String start = event.path("start").path("dateTime").asString(
            event.path("start").path("date").asString(""));
        texts.add("Calendar event: " + event.path("summary").asString("")
            + "\nStarts: " + start
            + "\nLocation: " + event.path("location").asString("")
            + "\n\n" + truncate(event.path("description").asString(""), 2000));
        if (texts.size() >= 1000) break;
      }
      pageToken = list.path("nextPageToken").asString("");
      if (pageToken.isBlank()) break;
    }
    return texts;
  }

  // --- HTTP helpers ---

  private JsonNode getJson(String url, String accessToken) throws Exception {
    HttpRequest req = HttpRequest.newBuilder()
        .uri(URI.create(url))
        .timeout(Duration.ofSeconds(30))
        .header("Authorization", "Bearer " + accessToken)
        .GET().build();
    HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
    if (res.statusCode() != 200) {
      throw new IllegalStateException("Google API status " + res.statusCode());
    }
    return mapper.readTree(res.body());
  }

  private JsonNode postForm(String url, Map<String, String> form) throws Exception {
    StringBuilder sb = new StringBuilder();
    form.forEach((k, v) -> {
      if (sb.length() > 0) sb.append('&');
      sb.append(enc(k)).append('=').append(enc(v));
    });
    HttpRequest req = HttpRequest.newBuilder()
        .uri(URI.create(url))
        .timeout(Duration.ofSeconds(30))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(sb.toString()))
        .build();
    HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
    if (res.statusCode() != 200) {
      throw new IllegalStateException("Google token status " + res.statusCode());
    }
    // Token revoke answers 200 with an empty body.
    return res.body() == null || res.body().isBlank()
        ? mapper.createObjectNode() : mapper.readTree(res.body());
  }

  private String redirectFrontend(String status, String familyId) {
    return redirectFrontend(status, familyId, null);
  }

  private String redirectFrontend(String status, String familyId,
                                  String handoffToken) {
    String location = frontendUrl + "/?google=" + enc(status);
    if (familyId != null && !familyId.isBlank()) {
      location += "&familyId=" + enc(familyId);
    }
    if (handoffToken != null && !handoffToken.isBlank()) {
      location += "&handoff=" + enc(handoffToken);
    }
    return location;
  }

  // Consent may return on a different frontend origin than it started,
  // where no access token is stored. A one-time handoff lets that
  // origin establish its own session without exposing the family code.
  private String createHomeHandoff(UUID familyId) {
    byte[] raw = new byte[32];
    new SecureRandom().nextBytes(raw);
    String token = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(raw);
    HomeHandoffToken row = new HomeHandoffToken();
    row.tokenHash = FamilyAccessService.sha256Hex(token);
    row.familyId = familyId;
    row.expiresAtMillis = System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000;
    handoffs.save(row);
    return token;
  }

  // "gmail,calendar" -> [gmail, calendar]; unknown/blank entries dropped,
  // canonical order kept. Null/blank -> empty list.
  private static List<String> parseSources(String raw) {
    List<String> out = new ArrayList<>();
    if (raw == null) return out;
    for (String source : ALL_SOURCES) {
      for (String part : raw.split(",")) {
        if (source.equalsIgnoreCase(part.trim())) out.add(source);
      }
    }
    return out;
  }

  // Request sources are already a DTO list; null means use granted
  // sources, while an empty/invalid list is a client error upstream.
  private static List<String> bodySources(GoogleSyncRequest request) {
    if (request == null || request.sources() == null) return null;
    return parseSources(String.join(",", request.sources()));
  }

  private static String scopesFor(List<String> sources) {
    List<String> scopes = new ArrayList<>();
    if (sources.contains("gmail")) scopes.add(GMAIL_SCOPE);
    if (sources.contains("calendar")) scopes.add(CALENDAR_SCOPE);
    return String.join(" ", scopes);
  }

  private static List<String> sourcesFromScopes(String scope) {
    List<String> out = new ArrayList<>();
    if (scope != null && scope.contains(GMAIL_SCOPE)) out.add("gmail");
    if (scope != null && scope.contains(CALENDAR_SCOPE)) out.add("calendar");
    return out;
  }

  // People for extraction: what the frontend sent, else the family's
  // stored members + Everyone (never a hardcoded family).
  private List<String> people(List<String> requested, Family family) {
    if (requested != null) {
      List<String> out = new ArrayList<>();
      for (String item : requested) {
        String name = item == null ? "" : item.trim();
        if (!name.isBlank()) out.add(name);
      }
      if (!out.isEmpty()) return out;
    }
    List<String> out = new ArrayList<>(family.storedMembers());
    out.add("Everyone");
    return out;
  }

  private static String truncate(String s, int max) {
    if (s == null) return "";
    return s.length() <= max ? s : s.substring(0, max);
  }

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, GoogleSourceCounts> toSourceCounts(
      Map<String, Object> counts) {
    Map<String, GoogleSourceCounts> out = new LinkedHashMap<>();
    counts.forEach((source, value) -> {
      Map<String, Object> row = (Map<String, Object>) value;
      Map<String, Integer> reasons =
          (Map<String, Integer>) row.getOrDefault("reasons", Map.of());
      out.put(source, new GoogleSourceCounts(
          ((Number) row.getOrDefault("found", 0)).intValue(),
          ((Number) row.getOrDefault("kept", 0)).intValue(),
          ((Number) row.getOrDefault("skipped", 0)).intValue(),
          Map.copyOf(reasons)));
    });
    return out;
  }

  private static ApiException notConfigured() {
    return error(HttpStatus.SERVICE_UNAVAILABLE, "Google sync not configured");
  }

  private static ApiException error(HttpStatus status, String message) {
    return new ApiException(status, message);
  }
}
