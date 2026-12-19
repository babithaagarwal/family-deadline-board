package com.familyboard.controller;

import com.familyboard.model.Family;
import com.familyboard.repository.FamilyRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Live Gmail and/or Google Calendar sync (read-only). Connect once;
// the frontend auto-syncs silently on app open (throttled) and
// auto-saves title+date items with duplicate skipping.
// The family picks Gmail only, Calendar only, or both; connect requests
// only the chosen scopes and sync only fetches the chosen sources.
//
// OAuth 2.0 authorization-code flow, server-side: the browser is sent to
// Google consent, Google redirects back to /api/google/callback, and the
// refresh token is stored on the Family (never returned in API JSON).
// POST /api/families/{id}/google/sync reads recent date-and-reminder Gmail
// messages and upcoming Calendar events, runs each through the same
// Gemini extraction as photo/paste, and returns PROPOSED items plus
// per-source found/kept/skipped counts (also logged server-side).
// Nothing is saved here; the frontend auto-saves title+date items and
// shows Add/Dismiss for the rest.
//
// Requires GOOGLE_CLIENT_ID + GOOGLE_CLIENT_SECRET (see
// docs/google-sync-setup.md). Without them every endpoint returns
// 503 {"error":"Google sync not configured"}.
@RestController
@RequestMapping("/api")
public class GoogleSyncController {
  private static final Logger log = LoggerFactory.getLogger(GoogleSyncController.class);
  private static final String GMAIL_SCOPE =
      "https://www.googleapis.com/auth/gmail.readonly";
  private static final String CALENDAR_SCOPE =
      "https://www.googleapis.com/auth/calendar.readonly";
  private static final List<String> ALL_SOURCES = List.of("gmail", "calendar");
  // Wide net: school notices (incl. ParentSquare), money, coupons/sales,
  // orders/deliveries. Extraction + the near/future-date filter below
  // keep only what belongs on the board.
  private static final String GMAIL_QUERY =
      "newer_than:30d (school OR ParentSquare OR deadline OR due OR appointment"
      + " OR coupon OR bill OR RSVP OR payment OR expires OR sale"
      + " OR \"% off\" OR order OR delivery)";

  private final FamilyRepository families;
  private final ExtractionController extraction;
  private final String clientId;
  private final String clientSecret;
  private final String redirectUri;
  private final String frontendUrl;
  private final ObjectMapper mapper = new ObjectMapper();
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10)).build();

  public GoogleSyncController(
      FamilyRepository families,
      ExtractionController extraction,
      @Value("${GOOGLE_CLIENT_ID:}") String clientId,
      @Value("${GOOGLE_CLIENT_SECRET:}") String clientSecret,
      @Value("${GOOGLE_REDIRECT_URI:https://family-deadline-board-api.onrender.com/api/google/callback}")
          String redirectUri,
      @Value("${FRONTEND_URL:https://snapnudge.vercel.app}") String frontendUrl) {
    this.families = families;
    this.extraction = extraction;
    this.clientId = clientId;
    this.clientSecret = clientSecret;
    this.redirectUri = redirectUri;
    this.frontendUrl = frontendUrl.replaceAll("/$", "");
  }

  private boolean configured() {
    return clientId != null && !clientId.isBlank()
        && clientSecret != null && !clientSecret.isBlank();
  }

  // Step 1: send the browser to Google consent, requesting only the
  // chosen sources' read-only scopes (?sources=gmail / calendar /
  // gmail,calendar; absent means both, for older links).
  @GetMapping("/google/connect")
  public ResponseEntity<?> connect(
      @RequestParam String familyId,
      @RequestParam(required = false) String sources) {
    if (!configured()) return notConfigured();
    List<String> chosen = sources == null ? ALL_SOURCES : parseSources(sources);
    if (chosen.isEmpty()) {
      return error(HttpStatus.BAD_REQUEST, "Pick Gmail, Calendar, or both");
    }
    try {
      families.findById(UUID.fromString(familyId)).orElseThrow();
    } catch (Exception e) {
      return error(HttpStatus.BAD_REQUEST, "Unknown family");
    }
    String url = "https://accounts.google.com/o/oauth2/v2/auth"
        + "?client_id=" + enc(clientId)
        + "&redirect_uri=" + enc(redirectUri)
        + "&response_type=code"
        + "&scope=" + enc(scopesFor(chosen))
        + "&access_type=offline"
        + "&prompt=consent"
        + "&state=" + enc(familyId + ":" + String.join(",", chosen));
    return ResponseEntity.status(HttpStatus.FOUND)
        .header(HttpHeaders.LOCATION, url).build();
  }

  // Step 2: Google redirects back with ?code&state. Exchange the code,
  // store the refresh token on the family, bounce back to the app.
  @GetMapping("/google/callback")
  public ResponseEntity<?> callback(
      @RequestParam(required = false) String code,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String error) {
    if (!configured()) return notConfigured();
    if (error != null || code == null || code.isBlank() || state == null) {
      return redirectFrontend("error");
    }
    try {
      // state is "familyId:sources" (older connects sent familyId alone,
      // which meant both sources).
      String[] parts = state.split(":", 2);
      List<String> chosen = parts.length > 1 ? parseSources(parts[1]) : ALL_SOURCES;
      if (chosen.isEmpty()) chosen = ALL_SOURCES;
      Family family = families.findById(UUID.fromString(parts[0])).orElseThrow();
      JsonNode token = postForm("https://oauth2.googleapis.com/token", Map.of(
          "code", code,
          "client_id", clientId,
          "client_secret", clientSecret,
          "redirect_uri", redirectUri,
          "grant_type", "authorization_code"));
      String refreshToken = token.path("refresh_token").asText("");
      if (refreshToken.isBlank()) {
        // prompt=consent should always yield one; without it we cannot
        // sync later, so treat as a failed connect.
        log.warn("Google callback returned no refresh token");
        return redirectFrontend("error");
      }
      family.googleRefreshToken = refreshToken;
      // Prefer the scopes Google says were actually granted; fall back
      // to what was requested in state.
      List<String> granted = sourcesFromScopes(token.path("scope").asText(""));
      family.googleSources = String.join(",", granted.isEmpty() ? chosen : granted);
      families.save(family);
      return redirectFrontend("connected");
    } catch (Exception e) {
      log.warn("Google callback failed: {}", e.getMessage());
      return redirectFrontend("error");
    }
  }

  // Step 3: read the selected sources, extract proposals, return unsaved.
  // Optional body: {people: [names], sources: ["gmail"|"calendar"]}.
  // Without sources, the sources granted at connect time are used.
  @PostMapping("/families/{familyId}/google/sync")
  public ResponseEntity<?> sync(
      @PathVariable UUID familyId,
      @RequestBody(required = false) Map<String, Object> body) {
    if (!configured()) return notConfigured();
    Family family = families.findById(familyId).orElse(null);
    if (family == null) return error(HttpStatus.NOT_FOUND, "Unknown family");
    if (family.googleRefreshToken == null || family.googleRefreshToken.isBlank()) {
      return error(HttpStatus.BAD_REQUEST, "Google not connected for this family");
    }
    List<String> people = people(body, family);
    List<String> stored = parseSources(family.googleSources);
    List<String> selected = bodySources(body);
    if (selected == null) selected = stored.isEmpty() ? ALL_SOURCES : stored;
    if (selected.isEmpty()) {
      return error(HttpStatus.BAD_REQUEST, "Pick Gmail, Calendar, or both");
    }
    // Never fetch a source that was not granted at connect time; the
    // family reconnects with it ticked to add it.
    if (!stored.isEmpty()) {
      List<String> grantedOnly = new ArrayList<>(selected);
      grantedOnly.retainAll(stored);
      if (grantedOnly.isEmpty()) {
        return error(HttpStatus.BAD_REQUEST,
            "Reconnect to grant the selected source");
      }
      selected = grantedOnly;
    }
    String today = LocalDate.now().toString();
    try {
      String accessToken = refreshAccessToken(family.googleRefreshToken);
      List<Map<String, Object>> proposals = new ArrayList<>();
      Map<String, Object> counts = new LinkedHashMap<>();
      for (String source : ALL_SOURCES) {
        if (!selected.contains(source)) continue;
        List<String> texts = "gmail".equals(source)
            ? gmailTexts(accessToken) : calendarTexts(accessToken);
        int kept = 0;
        for (String text : texts) {
          if (addProposal(proposals, text, source, today, people)) kept++;
        }
        counts.put(source, Map.of(
            "found", texts.size(), "kept", kept,
            "skipped", texts.size() - kept));
      }
      log.info("Google sync family={} sources={} counts={} proposals={}",
          familyId, selected, counts, proposals.size());
      Map<String, Object> result = new LinkedHashMap<>();
      result.put("proposals", proposals);
      result.put("counts", counts);
      return ResponseEntity.ok(result);
    } catch (Exception e) {
      log.warn("Google sync failed: {}", e.getMessage());
      return error(HttpStatus.SERVICE_UNAVAILABLE, "Google sync failed");
    }
  }

  // Disconnect (Settings): revoke at Google best-effort, then clear the
  // stored refresh token + granted sources either way, so auto-sync
  // stops and the Connect button comes back. Works even if the OAuth
  // env vars were removed after connecting.
  @PostMapping("/families/{familyId}/google/disconnect")
  public ResponseEntity<?> disconnect(@PathVariable UUID familyId) {
    Family family = families.findById(familyId).orElse(null);
    if (family == null) return error(HttpStatus.NOT_FOUND, "Unknown family");
    String refreshToken = family.googleRefreshToken;
    family.googleRefreshToken = null;
    family.googleSources = null;
    families.save(family);
    if (refreshToken != null && !refreshToken.isBlank()) {
      try {
        postForm("https://oauth2.googleapis.com/revoke",
            Map.of("token", refreshToken));
      } catch (Exception e) {
        // Already cleared locally; Google-side access can also be
        // removed at myaccount.google.com/permissions.
        log.warn("Google token revoke failed (cleared locally): {}",
            e.getMessage());
      }
    }
    return ResponseEntity.ok(Map.of("connected", false));
  }

  // Returns true when the item was kept as a proposal. Extractions
  // dated in the past (beyond a 1-day grace) or over a year out are
  // dropped — a wide Gmail net pulls in plenty of old mail whose dates
  // have already passed, and those never belong on the board. Dateless
  // extractions are kept so a manual Sync now can show them as
  // Add/Dismiss confirm cards.
  private boolean addProposal(List<Map<String, Object>> proposals, String text,
                              String source, String today, List<String> people) {
    if (text == null || text.isBlank()) return false;
    Map<String, Object> draft = extraction.extractTextDraft(text, today, people);
    if (draft == null) return false;
    if (!nearOrFutureDate(draft.get("date"), today)) return false;
    Map<String, Object> proposal = new LinkedHashMap<>(draft);
    proposal.put("source", source);
    proposals.add(proposal);
    return true;
  }

  private static boolean nearOrFutureDate(Object rawDate, String today) {
    String date = rawDate == null ? "" : String.valueOf(rawDate).trim();
    if (date.isBlank()) return true;
    try {
      LocalDate parsed = LocalDate.parse(date);
      LocalDate now = LocalDate.parse(today);
      return !parsed.isBefore(now.minusDays(1))
          && !parsed.isAfter(now.plusDays(366));
    } catch (Exception e) {
      return true; // unparseable: frontend confirm card decides
    }
  }

  private String refreshAccessToken(String refreshToken) throws Exception {
    JsonNode token = postForm("https://oauth2.googleapis.com/token", Map.of(
        "client_id", clientId,
        "client_secret", clientSecret,
        "refresh_token", refreshToken,
        "grant_type", "refresh_token"));
    String accessToken = token.path("access_token").asText("");
    if (accessToken.isBlank()) throw new IllegalStateException("No access token");
    return accessToken;
  }

  // --- Gmail (read-only) ---

  private List<String> gmailTexts(String accessToken) throws Exception {
    String listUrl = "https://gmail.googleapis.com/gmail/v1/users/me/messages"
        + "?maxResults=50&q=" + enc(GMAIL_QUERY);
    JsonNode list = getJson(listUrl, accessToken);
    List<String> texts = new ArrayList<>();
    for (JsonNode msg : list.path("messages")) {
      String id = msg.path("id").asText("");
      if (id.isBlank()) continue;
      JsonNode full = getJson(
          "https://gmail.googleapis.com/gmail/v1/users/me/messages/" + enc(id)
              + "?format=full", accessToken);
      String subject = header(full, "Subject");
      String from = header(full, "From");
      String date = header(full, "Date");
      String bodyText = bodyText(full.path("payload"));
      if (bodyText.isBlank()) bodyText = full.path("snippet").asText("");
      texts.add("Email subject: " + subject + "\nFrom: " + from
          + "\nDate: " + date + "\n\n" + truncate(bodyText, 4000));
    }
    return texts;
  }

  private String header(JsonNode message, String name) {
    for (JsonNode h : message.path("payload").path("headers")) {
      if (name.equalsIgnoreCase(h.path("name").asText())) {
        return h.path("value").asText("");
      }
    }
    return "";
  }

  // First text/plain part, recursively; base64url-decoded.
  private String bodyText(JsonNode part) {
    if (part == null || part.isMissingNode()) return "";
    if ("text/plain".equals(part.path("mimeType").asText())) {
      String data = part.path("body").path("data").asText("");
      if (!data.isBlank()) {
        try {
          return new String(Base64.getUrlDecoder().decode(data), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ignored) {
          return "";
        }
      }
    }
    for (JsonNode child : part.path("parts")) {
      String text = bodyText(child);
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
        String start = event.path("start").path("dateTime").asText(
            event.path("start").path("date").asText(""));
        texts.add("Calendar event: " + event.path("summary").asText("")
            + "\nStarts: " + start
            + "\nLocation: " + event.path("location").asText("")
            + "\n\n" + truncate(event.path("description").asText(""), 2000));
        if (texts.size() >= 1000) break;
      }
      pageToken = list.path("nextPageToken").asText("");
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

  private ResponseEntity<?> redirectFrontend(String status) {
    return ResponseEntity.status(HttpStatus.FOUND)
        .header(HttpHeaders.LOCATION, frontendUrl + "/?google=" + status).build();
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

  // Body sources may be a list (["gmail"]) or a string ("gmail,calendar").
  // Returns null when the body does not mention sources at all.
  private static List<String> bodySources(Map<String, Object> body) {
    if (body == null || !body.containsKey("sources")) return null;
    Object value = body.get("sources");
    if (value instanceof List<?> list) {
      List<String> parts = new ArrayList<>();
      for (Object item : list) {
        if (item != null) parts.add(String.valueOf(item));
      }
      return parseSources(String.join(",", parts));
    }
    return parseSources(value == null ? null : String.valueOf(value));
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
  private List<String> people(Map<String, Object> body, Family family) {
    if (body != null && body.get("people") instanceof List<?> list) {
      List<String> out = new ArrayList<>();
      for (Object item : list) {
        String name = item == null ? "" : String.valueOf(item).trim();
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

  private static ResponseEntity<Map<String, String>> notConfigured() {
    return error(HttpStatus.SERVICE_UNAVAILABLE, "Google sync not configured");
  }

  private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
    return ResponseEntity.status(status).body(Map.of("error", message));
  }
}
