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

// Live Gmail + Google Calendar sync (read-only, proposals only).
//
// OAuth 2.0 authorization-code flow, server-side: the browser is sent to
// Google consent, Google redirects back to /api/google/callback, and the
// refresh token is stored on the Family (never returned in API JSON).
// POST /api/families/{id}/google/sync reads recent deadline-ish Gmail
// messages and upcoming Calendar events, runs each through the same
// Gemini extraction as photo/paste, and returns PROPOSED items. Nothing
// is saved here; the frontend shows Add/Dismiss per proposal and only an
// explicit Add creates a board item.
//
// Requires GOOGLE_CLIENT_ID + GOOGLE_CLIENT_SECRET (see
// docs/google-sync-setup.md). Without them every endpoint returns
// 503 {"error":"Google sync not configured"}.
@RestController
@RequestMapping("/api")
public class GoogleSyncController {
  private static final Logger log = LoggerFactory.getLogger(GoogleSyncController.class);
  private static final String SCOPES =
      "https://www.googleapis.com/auth/gmail.readonly "
          + "https://www.googleapis.com/auth/calendar.readonly";
  private static final String GMAIL_QUERY =
      "newer_than:7d (school OR deadline OR due OR appointment OR coupon OR bill OR RSVP)";
  private static final List<String> DEFAULT_PEOPLE =
      List.of("Babitha", "Suresh", "Aarushi", "Ishita", "Everyone");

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
      @Value("${FRONTEND_URL:https://family-deadline-board.vercel.app}") String frontendUrl) {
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

  // Step 1: send the browser to Google consent. One connect covers both
  // Gmail and Calendar (both read-only scopes in a single consent).
  @GetMapping("/google/connect")
  public ResponseEntity<?> connect(@RequestParam String familyId) {
    if (!configured()) return notConfigured();
    try {
      families.findById(UUID.fromString(familyId)).orElseThrow();
    } catch (Exception e) {
      return error(HttpStatus.BAD_REQUEST, "Unknown family");
    }
    String url = "https://accounts.google.com/o/oauth2/v2/auth"
        + "?client_id=" + enc(clientId)
        + "&redirect_uri=" + enc(redirectUri)
        + "&response_type=code"
        + "&scope=" + enc(SCOPES)
        + "&access_type=offline"
        + "&prompt=consent"
        + "&state=" + enc(familyId);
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
      Family family = families.findById(UUID.fromString(state)).orElseThrow();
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
      families.save(family);
      return redirectFrontend("connected");
    } catch (Exception e) {
      log.warn("Google callback failed: {}", e.getMessage());
      return redirectFrontend("error");
    }
  }

  // Step 3: read Gmail + Calendar, extract proposals, return unsaved.
  // Optional body: {people: [names]}.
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
    List<String> people = people(body);
    String today = LocalDate.now().toString();
    try {
      String accessToken = refreshAccessToken(family.googleRefreshToken);
      List<Map<String, Object>> proposals = new ArrayList<>();
      for (String text : gmailTexts(accessToken)) {
        addProposal(proposals, text, "gmail", today, people);
      }
      for (String text : calendarTexts(accessToken)) {
        addProposal(proposals, text, "calendar", today, people);
      }
      return ResponseEntity.ok(proposals);
    } catch (Exception e) {
      log.warn("Google sync failed: {}", e.getMessage());
      return error(HttpStatus.SERVICE_UNAVAILABLE, "Google sync failed");
    }
  }

  private void addProposal(List<Map<String, Object>> proposals, String text,
                           String source, String today, List<String> people) {
    if (text == null || text.isBlank()) return;
    Map<String, Object> draft = extraction.extractTextDraft(text, today, people);
    if (draft == null) return;
    Map<String, Object> proposal = new LinkedHashMap<>(draft);
    proposal.put("source", source);
    proposals.add(proposal);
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
        + "?maxResults=10&q=" + enc(GMAIL_QUERY);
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

  private List<String> calendarTexts(String accessToken) throws Exception {
    Instant now = Instant.now();
    String url = "https://www.googleapis.com/calendar/v3/calendars/primary/events"
        + "?timeMin=" + enc(now.toString())
        + "&timeMax=" + enc(now.plus(14, ChronoUnit.DAYS).toString())
        + "&maxResults=20&singleEvents=true&orderBy=startTime";
    JsonNode list = getJson(url, accessToken);
    List<String> texts = new ArrayList<>();
    for (JsonNode event : list.path("items")) {
      String start = event.path("start").path("dateTime").asText(
          event.path("start").path("date").asText(""));
      texts.add("Calendar event: " + event.path("summary").asText("")
          + "\nStarts: " + start
          + "\nLocation: " + event.path("location").asText("")
          + "\n\n" + truncate(event.path("description").asText(""), 2000));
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
    return mapper.readTree(res.body());
  }

  private ResponseEntity<?> redirectFrontend(String status) {
    return ResponseEntity.status(HttpStatus.FOUND)
        .header(HttpHeaders.LOCATION, frontendUrl + "/?google=" + status).build();
  }

  private List<String> people(Map<String, Object> body) {
    if (body != null && body.get("people") instanceof List<?> list) {
      List<String> out = new ArrayList<>();
      for (Object item : list) {
        String name = item == null ? "" : String.valueOf(item).trim();
        if (!name.isBlank()) out.add(name);
      }
      if (!out.isEmpty()) return out;
    }
    return DEFAULT_PEOPLE;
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
