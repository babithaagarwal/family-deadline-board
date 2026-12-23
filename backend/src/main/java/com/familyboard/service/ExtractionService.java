package com.familyboard.service;

import com.familyboard.dto.IntegrationDtos.ExtractPhotoRequest;
import com.familyboard.dto.IntegrationDtos.ExtractTextRequest;
import com.familyboard.exception.ApiException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Real AI extraction via Google Gemini (server-side only; the API key
// never reaches the browser). Returns a DRAFT board item; the frontend
// auto-saves reads with a title+date at >=0.5 confidence (Undo) and
// sends the rest to the confirm screen. Requires GEMINI_API_KEY;
// without it (or if Gemini fails) returns 503 so the frontend can fall
// back to manual entry. No SDK dependency: one POST with
// java.net.http.HttpClient, JSON via Jackson 3. The controller only
// adapts HTTP DTOs; extraction rules and provider calls live here.
@Service
public class ExtractionService {
  private static final Logger log = LoggerFactory.getLogger(ExtractionService.class);
  // Tried in order until one returns 200: model availability varies by
  // API key/project, and a 404 for one name should not kill extraction.
  private static final List<String> GEMINI_MODELS = List.of("gemini-3.5-flash-lite", "gemini-3.8-flash",
      "gemini-3.1-flash-lite-preview", "gemini-flash-latest");
  private static final String GEMINI_URL_TEMPLATE =
      "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent";
  // Transient Gemini failures (busy/rate-limited/5xx, network blips,
  // empty or unparseable replies) get a second round over the models
  // that failed transiently, with backoff, inside an overall deadline
  // so the phone is not left spinning. A single transient 503
  // should not lose an invite read.
  private static final int MAX_ROUNDS = 2;
  // Photo priority over background Gmail sync: the free Gemini quota
  // is shared, and hourly sync re-extracting the inbox starved photo
  // reads ("AI is busy" on a clear invite). Background extraction
  // (hourly sync) yields while a user photo/text read is in flight or
  // just finished, pauses after a 429/503, tries fewer models, and
  // never retries; user reads keep the full model fallback + retry.
  private static final AtomicInteger USER_EXTRACTS_IN_FLIGHT =
      new AtomicInteger();
  private static final AtomicLong LAST_USER_EXTRACT_AT = new AtomicLong();
  private static final AtomicLong AI_BUSY_UNTIL = new AtomicLong();
  private static final long USER_PRIORITY_GRACE_MS = 60_000;
  private static final long BUSY_PAUSE_MS = 10 * 60_000;
  private static final long DEADLINE_MS = 75_000;
  private static final long PER_ATTEMPT_MS = 25_000;
  private static final List<String> FIELDS = List.of(
      "title", "person", "hosts", "category", "date", "time", "location",
      "amount", "actionNeeded", "sourceText", "confidence");

  private final String apiKey;
  private final FamilyAccessService access;
  private final JsonMapper mapper = JsonMapper.builder().build();
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10)).build();

  public ExtractionService(@Value("${GEMINI_API_KEY:}") String apiKey,
                           FamilyAccessService access) {
    this.apiKey = apiKey;
    this.access = access;
  }

  // Photo/screenshot extraction. Returns a draft; never saves it.
  public Map<String, Object> fromPhoto(ExtractPhotoRequest request) {
    access.requireAny();
    String imageBase64 = request == null ? "" : str(request.imageBase64());
    if (imageBase64.isBlank()) {
      throw error(HttpStatus.BAD_REQUEST, "imageBase64 is required");
    }
    String mimeType = str(request.mimeType());
    if (mimeType.isBlank()) mimeType = "image/jpeg";
    int comma = imageBase64.indexOf(',');
    if (imageBase64.startsWith("data:") && comma > 0) {
      imageBase64 = imageBase64.substring(comma + 1);
    }

    ObjectNode inlineData = mapper.createObjectNode();
    inlineData.put("mimeType", mimeType);
    inlineData.put("data", imageBase64);
    ObjectNode imagePart = mapper.createObjectNode();
    imagePart.set("inlineData", inlineData);

    Map<String, Object> body = new LinkedHashMap<>();
    body.put("today", request.today());
    body.put("people", request.people());
    boolean shopping = "shopping".equals(str(request.mode()));
    return extract(shopping
        ? shoppingPrompt(body)
        : prompt(body, "the attached photo/screenshot of a notice"),
        imagePart, false, people(request.people()), "");
  }

  // Pasted/spoken-text extraction. Returns a draft; never saves it.
  public Map<String, Object> fromText(ExtractTextRequest request) {
    access.requireAny();
    String text = request == null ? "" : str(request.text());
    if (text.isBlank()) {
      throw error(HttpStatus.BAD_REQUEST, "text is required");
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("today", request.today());
    body.put("people", request.people());
    return extract(prompt(body, "the notice text below")
        + "\n\nNotice text:\n" + text,
        null, false, people(request.people()), text);
  }

  // Reused by Google sync: extract a draft from plain text (email/event),
  // or return null if AI is unavailable/fails. Never saves anything.
  public Map<String, Object> extractTextDraft(String text, String today, List<String> people) {
    return extractTextDraft(text, today, people, false);
  }

  // gmail=true: strict meaningful-only extraction for inbox sync.
  public Map<String, Object> extractTextDraft(String text, String today,
                                              List<String> people, boolean gmail) {
    return extractTextDraft(text, today, people, gmail, false);
  }

  // background=true: hourly sync. Yields to user photo reads and to
  // the busy pause, so inbox extraction never starves a snapped
  // invite of quota; skipped messages stay unseen and retry later.
  public Map<String, Object> extractTextDraft(String text, String today,
                                              List<String> people, boolean gmail,
                                              boolean background) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("today", today == null ? "" : today);
    body.put("people", people == null ? List.of() : people);
    String extra = gmail
        ? "\n\nThis is an EMAIL from the family inbox. Keep it ONLY if it "
          + "needs action or money by a future date: a bill/payment due, a "
          + "school deadline or form to return/sign, an appointment, an "
          + "RSVP/sign-up deadline, a delivery arriving that needs someone "
          + "home, a real coupon only: earned dollar cash/rewards "
          + "(like earned store cash — keep it even with no expiry date "
          + "in the email, date=\"\", actionNeeded=\"Check expiry in "
          + "the store app\"), or a coupon/promo code of 40% off or "
          + "more (or $-off) with a stated expiry date, or "
          + "a real applied-job interview scheduled/invitation or "
          + "application action-required naming the company (put the "
          + "company in the title, e.g. \"Interview scheduled with Acme\"). A sale "
          + "is never a coupon, even at 50-75% off. "
          + "Store/member/promotional credit (for example unused "
          + "store credit) is never a coupon. "
          + "General organization announcements are NOT meaningful: team "
          + "or committee selections, registrations/applications/"
          + "enrollment open to the public or community, tryouts, "
          + "newsletters, bulletins and broadcasts must return title=\"\" "
          + "confidence=0 UNLESS the email shows a named family member "
          + "is personally registered, selected, invited or confirmed, "
          + "an RSVP addressed to them, or a school/payment/appointment "
          + "action for their child/member. A generic \"register by the "
          + "deadline\" announcement is not a family sign-up. "
          + "For anything else — sales/deals/promos at ANY percent, product "
          + "offers (sweaters, clothing), free shipping offers, newsletters "
          + "or daily/morning editions, holiday/greeting notes, bus or "
          + "general school announcements with nothing to do, build/CI/"
          + "deployment/GitHub/Render/Vercel alerts, trade confirmations, "
          + "job alerts/opportunities/listings or roles-closing mail (only "
          + "a real interview/action-required for a job already applied "
          + "to counts), receipts for things already paid — return title=\"\", "
          + "date=\"\", confidence=0. Never use the email's received date "
          + "as the item date; date must be the future due/event/expiry "
          + "date stated in the email, else title=\"\" confidence=0 "
          + "(earned dollar cash/rewards above is the one exception)."
        : "";
    try {
      return extract(prompt(body, "the notice text below") + extra
          + "\n\nNotice text:\n" + text, null, background, people, text);
    } catch (ApiException e) {
      return null;
    }
  }

  private String prompt(Map<String, Object> body, String source) {
    String today = str(body.get("today"));
    if (today.isBlank()) today = LocalDate.now().toString();
    List<String> people = people(body.get("people"));
    String peopleList = people.isEmpty() ? "[]" : String.join(", ", people);
    return "You extract one family date or reminder from " + source + " "
        + "(a school notice, invite/event, bill, appointment, coupon, or sign-up).\n"
        + "Today is " + today + ". Resolve relative dates like \"tomorrow\" or "
        + "\"this Friday\" against today.\n"
        + "Family members: " + peopleList + ".\n"
        + "Reply with ONLY a JSON object, no markdown, no explanation, with exactly these fields:\n"
        + "{\n"
        + "  \"title\": \"exact event/item name as printed, including names\",\n"
        + "  \"person\": \"one of the family members above, or Everyone\",\n"
        + "  \"hosts\": \"host/organizer names exactly as printed, or \\\"\\\"\",\n"
        + "  \"category\": \"school|appointment|bill|coupon|signup|event|shopping|other\",\n"
        + "  \"date\": \"yyyy-mm-dd, or \\\"\\\" for shopping with no buy-by date\",\n"
        + "  \"time\": \"HH:mm in 24h, or \\\"\\\" if none\",\n"
        + "  \"location\": \"place, or \\\"\\\"\",\n"
        + "  \"amount\": \"money amount like $42.50, or \\\"\\\"\",\n"
        + "  \"actionNeeded\": \"what the parent must do, or \\\"\\\"\",\n"
        + "  \"sourceText\": \"exact title line | date/time line | invited-by line\",\n"
        + "  \"confidence\": 0.0\n"
        + "}\n"
        + "Title rules: copy the exact proper name/headline as printed, "
        + "especially the largest or quoted words on an invite. Keep every "
        + "name in it: a headline like \"Spring Community Festival\" is "
        + "the title, never just \"Festival\" or \"Event\"; \"Member Two's Birthday "
        + "Party\" is the title, never just \"Birthday Party\". Do not "
        + "shorten, translate, or replace a printed event name with a "
        + "generic word. Only invent a short title when no name is printed.\n"
        + "Person rules: scan the title/headline first, then the whole "
        + "notice. If a family member is named in the title, as the guest "
        + "of honor, or as the student/patient/child the item is for "
        + "(including possessives like \"Member Two's\"), person is that member. "
        + "Invites for the whole family, and notices naming no family "
        + "member as the subject, are person=\"Everyone\". Never guess a "
        + "child or default to any one person.\n"
        + "Hosts rules: hosts is separate from person. Copy the full "
        + "names after \"Invited by\", \"Hosted by\", \"Organized by\", or "
        + "\"Presented by\" exactly (for example hosts=\"Host One and "
        + "Host Two\"), even when they are not family members. "
        + "Hosts alone never make person that host; a family invite with "
        + "only hosts named is still person=\"Everyone\". If no host is "
        + "printed, hosts=\"\".\n"
        + "sourceText must include the exact lines proving the title, "
        + "date/time, and hosts, separated by \" | \" — do not return only "
        + "the date line and drop the event/host names.\n"
        + "Category rules: use \"event\" for invites, parties, bhajan, "
        + "celebrations and other gatherings to attend. Use \"shopping\" "
        + "when something needs buying (groceries, household items, "
        + "\"ran out of\", \"add X to the shopping list\"); for shopping, "
        + "title is the item name (with quantity if said, e.g. \"Milk x 2\"), "
        + "hosts=\"\", actionNeeded is \"Buy\", and date is \"\" unless a "
        + "buy-by date is explicitly given. For a voice command, ignore "
        + "filler like \"add\" / \"remind me\" and extract the actual item "
        + "and date/time. Spoken events count too: \"Bhajan Saturday "
        + "6:30pm\" is category=\"event\", person=\"Everyone\", "
        + "title=\"Bhajan\", date=that Saturday, time=\"18:30\". \"Dentist "
        + "Dec 22 12:20\" is category=\"appointment\".\n"
        + "confidence is a number from 0 to 1 for how sure you are overall. "
        + "A clearly printed exact title plus date is at least 0.85, even "
        + "when person is Everyone and the hosts are not family members. "
        + "If there is no clear date (and it is not shopping), still return "
        + "the JSON with your best guess and a low confidence.";
  }

  // Shopping photo: empty packet/bottle or a receipt -> one item to buy.
  private String shoppingPrompt(Map<String, Object> body) {
    String today = str(body.get("today"));
    if (today.isBlank()) today = LocalDate.now().toString();
    List<String> people = people(body.get("people"));
    String peopleList = people.isEmpty() ? "[]" : String.join(", ", people);
    return "The attached photo shows a grocery/household item that has run "
        + "out (empty packet, bottle, or container) or a shopping receipt. "
        + "Extract ONE item the family needs to buy.\n"
        + "Today is " + today + ". Family members: " + peopleList + ".\n"
        + "Reply with ONLY a JSON object, no markdown, no explanation, with exactly these fields:\n"
        + "{\n"
        + "  \"title\": \"item name, with quantity/size if visible (e.g. Milk 1 gallon)\",\n"
        + "  \"person\": \"Everyone\",\n"
        + "  \"hosts\": \"\",\n"
        + "  \"category\": \"shopping\",\n"
        + "  \"date\": \"\",\n"
        + "  \"time\": \"\",\n"
        + "  \"location\": \"store name if on a receipt, else \\\"\\\"\",\n"
        + "  \"amount\": \"price if visible, else \\\"\\\"\",\n"
        + "  \"actionNeeded\": \"Buy\",\n"
        + "  \"sourceText\": \"brand/product line you read\",\n"
        + "  \"confidence\": 0.0\n"
        + "}\n"
        + "confidence is 0 to 1 for how sure you are of the item name. "
        + "If you cannot tell what the item is, return a low confidence.";
  }

  // True when background extraction must wait: a user read is running
  // or just ran, or Gemini recently said busy/rate-limited.
  static boolean backgroundMustYield(long now) {
    return USER_EXTRACTS_IN_FLIGHT.get() > 0
        || now - LAST_USER_EXTRACT_AT.get() < USER_PRIORITY_GRACE_MS
        || now < AI_BUSY_UNTIL.get();
  }

  private Map<String, Object> extract(
      String prompt, ObjectNode imagePart, boolean background,
      List<String> people, String sourceHint) {
    if (background && backgroundMustYield(System.currentTimeMillis())) {
      throw error(HttpStatus.SERVICE_UNAVAILABLE,
          messageForReason("busy"), "busy", true);
    }
    if (!background) {
      USER_EXTRACTS_IN_FLIGHT.incrementAndGet();
      LAST_USER_EXTRACT_AT.set(System.currentTimeMillis());
    }
    try {
      return extractNow(prompt, imagePart, background, people, sourceHint);
    } finally {
      if (!background) {
        USER_EXTRACTS_IN_FLIGHT.decrementAndGet();
        LAST_USER_EXTRACT_AT.set(System.currentTimeMillis());
      }
    }
  }

  private Map<String, Object> extractNow(
      String prompt, ObjectNode imagePart, boolean background,
      List<String> people, String sourceHint) {
    if (apiKey == null || apiKey.isBlank()) {
      log.warn("GEMINI_API_KEY is not set; AI extraction unavailable");
      throw error(HttpStatus.SERVICE_UNAVAILABLE,
          "AI reading is not set up yet — fill the fields below.", "not_configured", false);
    }
    final String payload;
    try {
      ArrayNode parts = mapper.createArrayNode();
      if (imagePart != null) parts.add(imagePart);
      ObjectNode textPart = mapper.createObjectNode();
      textPart.put("text", prompt);
      parts.add(textPart);

      ObjectNode content = mapper.createObjectNode();
      content.set("parts", parts);
      ArrayNode contents = mapper.createArrayNode();
      contents.add(content);

      ObjectNode generationConfig = mapper.createObjectNode();
      generationConfig.put("responseMimeType", "application/json");

      ObjectNode requestBody = mapper.createObjectNode();
      requestBody.set("contents", contents);
      requestBody.set("generationConfig", generationConfig);
      payload = mapper.writeValueAsString(requestBody);
    } catch (Exception e) {
      log.warn("Could not build Gemini request: {}", e.getMessage());
      throw error(HttpStatus.SERVICE_UNAVAILABLE,
          "AI couldn't read this — fill the fields below.", "unreadable", true);
    }

    long deadline = System.currentTimeMillis()
        + (background ? PER_ATTEMPT_MS + 5_000 : DEADLINE_MS);
    int maxRounds = background ? 1 : MAX_ROUNDS;
    String lastReason = "unavailable";
    // Background tries only the first two models, once each: a quota
    // wall should cost one or two calls, not a full fallback sweep.
    List<String> models = background
        ? GEMINI_MODELS.subList(0, Math.min(2, GEMINI_MODELS.size()))
        : GEMINI_MODELS;
    for (int round = 1; round <= maxRounds && !models.isEmpty(); round++) {
      List<String> retryModels = new ArrayList<>();
      for (String model : models) {
        long remaining = deadline - System.currentTimeMillis();
        if (remaining <= 1_000) break;
        try {
          HttpRequest req = HttpRequest.newBuilder()
              .uri(URI.create(String.format(GEMINI_URL_TEMPLATE, model)))
              .timeout(Duration.ofMillis(Math.min(PER_ATTEMPT_MS, remaining)))
              .header("x-goog-api-key", apiKey)
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(payload))
              .build();
          HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
          if (res.statusCode() == 200) {
            Map<String, Object> draft = parseDraft(responseText(res.body()), people, sourceHint);
            if (draft != null) {
              draft.put("needsConfirm", true);
              return draft;
            }
            // Empty/blocked/unparseable reply: another model (or a
            // retry of this one) often reads the same photo fine.
            log.warn("Gemini model {} returned no readable draft (round {})", model, round);
            lastReason = "unreadable";
            retryModels.add(model);
            continue;
          }
          String errorBody = res.body() == null ? "" : res.body();
          log.warn("Gemini model {} failed with status {} (round {}): {}",
              model, res.statusCode(), round,
              errorBody.substring(0, Math.min(300, errorBody.length())));
          lastReason = reasonForStatus(res.statusCode());
          if ("busy".equals(lastReason)) {
            // Pause background extraction; user reads still try.
            AI_BUSY_UNTIL.set(System.currentTimeMillis() + BUSY_PAUSE_MS);
            if (background) break;
          }
          if (isRetryableStatus(res.statusCode())) retryModels.add(model);
          // 404 = model not available to this key: next model, no retry.
          // 400/401/403 = request/key problem: other models may still
          // work (400 can be model-specific), but retrying won't help.
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          log.warn("Gemini extraction interrupted");
          throw error(HttpStatus.SERVICE_UNAVAILABLE,
              "AI reading was interrupted — try again, or fill the fields below.",
              "unavailable", true);
        } catch (Exception e) {
          // Network/timeout blip on one model must not kill the read.
          log.warn("Gemini model {} call failed (round {}): {}",
              model, round, e.getMessage());
          lastReason = "unavailable";
          retryModels.add(model);
        }
      }
      models = retryModels;
      if (round < maxRounds && !models.isEmpty()) {
        long backoff = round * 1_500L;
        if (System.currentTimeMillis() + backoff >= deadline) break;
        try {
          Thread.sleep(backoff);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }
    throw error(HttpStatus.SERVICE_UNAVAILABLE, messageForReason(lastReason),
        lastReason, !"not_configured".equals(lastReason));
  }

  static boolean isRetryableStatus(int status) {
    return status == 408 || status == 429 || status >= 500;
  }

  static String reasonForStatus(int status) {
    if (status == 429 || status == 503) return "busy";
    if (status == 400) return "rejected";
    return "unavailable";
  }

  static String messageForReason(String reason) {
    return switch (reason) {
      case "busy" -> "AI is busy right now — wait a minute and snap it again, "
          + "or fill the fields below.";
      case "rejected" -> "AI couldn't accept this photo — try a clearer, "
          + "closer screenshot, or fill the fields below.";
      case "unreadable" -> "AI couldn't read the details in this photo — "
          + "try a closer screenshot showing the date, or fill the fields below.";
      default -> "AI reading is unavailable right now — try again in a "
          + "minute, or fill the fields below.";
    };
  }

  // candidates[0].content.parts[*].text, concatenated.
  private String responseText(String responseJson) throws Exception {
    JsonNode root = mapper.readTree(responseJson);
    JsonNode parts = root.path("candidates").path(0).path("content").path("parts");
    StringBuilder sb = new StringBuilder();
    if (parts.isArray()) {
      for (JsonNode part : parts) {
        if (part.hasNonNull("text")) sb.append(part.get("text").asString());
      }
    }
    return sb.toString();
  }

  // Parse the model's JSON (tolerating code fences / surrounding prose)
  // and normalize to exactly the fields the frontend expects.
  @SuppressWarnings("unchecked")
  private Map<String, Object> parseDraft(String text, List<String> people,
                                         String sourceHint) {
    if (text == null) return null;
    String cleaned = text.trim()
        .replaceAll("(?s)^```(?:json)?\\s*", "")
        .replaceAll("(?s)\\s*```$", "")
        .trim();
    int start = cleaned.indexOf('{');
    int end = cleaned.lastIndexOf('}');
    if (start < 0 || end <= start) return null;
    try {
      Map<String, Object> parsed = mapper.readValue(
          cleaned.substring(start, end + 1), Map.class);
      Map<String, Object> draft = new LinkedHashMap<>();
      for (String field : FIELDS) {
        Object value = parsed.get(field);
        if ("confidence".equals(field)) {
          draft.put(field, value instanceof Number n ? n.doubleValue() : 0.0);
        } else {
          draft.put(field, value == null ? "" : String.valueOf(value).trim());
        }
      }
      return normalizeDraft(draft, people, sourceHint);
    } catch (Exception e) {
      return null;
    }
  }


  // Deterministic backstop behind the prompt. Invites kept coming back
  // with the names dropped: title="Bhajan"/"Event" instead of the exact
  // printed headline, hosts missing, and person="Everyone" even when
  // the event was named for a family member — so the board showed a
  // generic event and moderate confidence blocked auto-save. Recover
  // title/hosts/person from the exact source lines (and, for pasted /
  // synced text, the notice itself) before the draft reaches the phone.
  static Map<String, Object> normalizeDraft(Map<String, Object> draft,
                                            List<String> people,
                                            String sourceHint) {
    String sourceText = str(draft.get("sourceText"));
    String haystack = (sourceText + "\n" + str(sourceHint)).trim();

    String hosts = cleanHosts(str(draft.get("hosts")));
    if (hosts.isBlank()) hosts = recoverHosts(haystack);
    draft.put("hosts", hosts);

    String title = recoverTitle(cleanTitle(str(draft.get("title"))), haystack);
    draft.put("title", title);

    draft.put("person", resolvePerson(str(draft.get("person")), title,
        haystack, hosts, people));

    String category = str(draft.get("category")).toLowerCase(Locale.ROOT);
    if (!hosts.isBlank() && (category.isBlank() || "other".equals(category))) {
      category = "event";
    }
    draft.put("category", category);

    String date = normalizeDate(str(draft.get("date")));
    draft.put("date", date);
    String time = normalizeTime(str(draft.get("time")));
    if (time.isBlank() && str(draft.get("date")).length() >= 16) {
      time = normalizeTime(str(draft.get("date")).substring(11, 16));
    }
    draft.put("time", time);

    // Keep the names with the item: source text shows the exact title
    // and who hosted, even if the model returned only a date line.
    List<String> parts = new ArrayList<>();
    if (!title.isBlank() && !containsIgnoreCase(sourceText, title)) {
      parts.add(title);
    }
    if (!sourceText.isBlank()) parts.add(sourceText);
    if (!hosts.isBlank() && !containsIgnoreCase(sourceText, hosts)) {
      parts.add("Hosted by " + hosts);
    }
    String enriched = String.join(" | ", parts);
    draft.put("sourceText",
        enriched.length() > 900 ? enriched.substring(0, 900).trim() : enriched);

    double confidence = draft.get("confidence") instanceof Number n
        ? n.doubleValue() : 0.0;
    confidence = Math.max(0.0, Math.min(1.0, confidence));
    if (!title.isBlank() && !isGenericTitle(title) && isValidDate(date)) {
      int evidence = 0;
      if (!time.isBlank()) evidence++;
      if (!str(draft.get("location")).isBlank()) evidence++;
      if (!hosts.isBlank()) evidence++;
      if (containsIgnoreCase(haystack, title)) evidence++;
      // A clear printed name + date should auto-save on upload, not
      // sit in confirm because the model hedged its confidence.
      confidence = Math.max(confidence, evidence >= 2 ? 0.75 : 0.55);
    }
    draft.put("confidence", confidence);
    return draft;
  }

  private static String recoverTitle(String title, String haystack) {
    if (haystack == null || haystack.isBlank()) return title;
    String quoted = quotedTitle(title, haystack);
    if (!quoted.isBlank()) return quoted;
    String expanded = expandTitleSuffix(title, haystack);
    if (!expanded.isBlank()) return expanded;
    if (!title.isBlank() && !isGenericTitle(title)) return title;
    String invited = invitedTitle(haystack);
    if (!invited.isBlank()) return invited;
    String phrase = eventPhrase(haystack);
    if (!phrase.isBlank()) return phrase;
    String line = lineTitle(haystack);
    return line.isBlank() ? title : line;
  }

  private static String quotedTitle(String title, String haystack) {
    Matcher m = Pattern.compile("[“\"]([^”\"]{3,90})[”\"]").matcher(haystack);
    String best = "";
    while (m.find()) {
      String candidate = cleanTitle(m.group(1));
      if (candidate.isBlank() || isGenericTitle(candidate)) continue;
      boolean useful = title.isBlank() || isGenericTitle(title)
          || containsIgnoreCase(candidate, title);
      if (useful && candidate.length() > best.length()) best = candidate;
    }
    return best;
  }

  // "Festival" + source "… Spring Community Festival …" -> full name.
  // Walks back over capitalized/possessive words before the title.
  private static String expandTitleSuffix(String title, String haystack) {
    if (title.isBlank()) return "";
    String lowerHay = haystack.toLowerCase(Locale.ROOT);
    String lowerTitle = title.toLowerCase(Locale.ROOT);
    String best = "";
    int from = 0;
    while (true) {
      int idx = lowerHay.indexOf(lowerTitle, from);
      if (idx < 0) break;
      from = idx + lowerTitle.length();
      String before = haystack.substring(0, idx).trim();
      String[] tokens = before.isBlank() ? new String[0] : before.split("\\s+");
      List<String> head = new ArrayList<>();
      for (int i = tokens.length - 1; i >= 0 && head.size() < 7; i--) {
        String token = tokens[i].replaceAll("^[“\"'(\\[{]+|[”\"')\\]},:;]+$", "");
        if (token.isBlank() || token.contains("|") || token.contains(":")) break;
        String lower = token.toLowerCase(Locale.ROOT);
        if (List.of("you", "join", "celebrate", "save", "please", "date",
            "time", "venue", "location", "hosted", "invited", "subject",
            "calendar").contains(lower)) break;
        boolean connector = List.of("and", "of", "the", "&").contains(lower);
        boolean proper = !token.isEmpty()
            && Character.isUpperCase(token.charAt(0));
        if (!proper && !connector) break;
        head.add(0, token);
      }
      while (!head.isEmpty() && List.of("and", "of", "the", "&")
          .contains(head.get(0).toLowerCase(Locale.ROOT))) {
        head.remove(0);
      }
      if (head.isEmpty()) continue;
      String printedTitle = haystack.substring(idx, idx + title.length());
      String candidate = cleanTitle(String.join(" ", head) + " " + printedTitle);
      if (candidate.length() > title.length()
          && candidate.length() > best.length()) {
        best = candidate;
      }
    }
    return best;
  }

  private static String invitedTitle(String haystack) {
    Matcher m = Pattern.compile(
        "(?i)(?:invited to|join us for|celebrate|event|title)\\s*[:\\-]?\\s*"
            + "[“\"]?([^\\n|.;]{3,90})").matcher(haystack);
    while (m.find()) {
      String candidate = cleanTitle(m.group(1)
          .replaceAll("(?i)\\s+on\\s+(january|february|march|april|may|june|"
              + "july|august|september|october|november|december|\\d).*$", "")
          .replaceAll("(?i)\\s+at\\s+\\d.*$", ""));
      if (!candidate.isBlank() && !isGenericTitle(candidate)) return candidate;
    }
    return "";
  }

  private static String eventPhrase(String haystack) {
    Matcher m = Pattern.compile(
        "((?:[A-Z][A-Za-z'’.-]*\\s+){1,7}(?:Bhajan|Party|Wedding|Reception|"
            + "Celebration|Festival|Ceremony|Shower|Graduation|Recital|"
            + "Tournament|Appointment))\\b").matcher(haystack);
    String best = "";
    while (m.find()) {
      String candidate = cleanTitle(m.group(1));
      if (!isGenericTitle(candidate) && candidate.length() > best.length()) {
        best = candidate;
      }
    }
    return best;
  }

  private static String lineTitle(String haystack) {
    for (String rawLine : haystack.split("[\\r\\n|]+")) {
      String line = rawLine.trim();
      String lower = line.toLowerCase(Locale.ROOT);
      if (lower.startsWith("subject:")) line = line.substring(8).trim();
      else if (lower.startsWith("calendar event:")) line = line.substring(15).trim();
      lower = line.toLowerCase(Locale.ROOT);
      if (line.length() < 3 || line.length() > 90) continue;
      if (lower.matches("^(date|time|venue|location|host|hosts|hosted by|"
          + "invited by|organized by|presented by|rsvp|from|to|hi|hello|"
          + "dear|you are|join us|please|starts|prasadam)\\b.*")) continue;
      if (lower.matches(".*\\d{1,2}:\\d{2}.*")) continue;
      if (lower.matches(".*\\b(january|february|march|april|may|june|july|"
          + "august|september|october|november|december)\\s+\\d{1,2}.*")) continue;
      String candidate = cleanTitle(line);
      if (!candidate.isBlank() && !isGenericTitle(candidate)
          && candidate.split("\\s+").length <= 12) {
        return candidate;
      }
    }
    return "";
  }

  private static String recoverHosts(String haystack) {
    Matcher m = Pattern.compile(
        "(?i)\\b(?:invited by|hosted by|organized by|organised by|"
            + "presented by|hosts?)\\s*[:\\-]?\\s*([^\\n|.;]+)")
        .matcher(haystack == null ? "" : haystack);
    while (m.find()) {
      String hosts = cleanHosts(m.group(1));
      if (!hosts.isBlank()) return hosts;
    }
    return "";
  }

  private static String cleanHosts(String raw) {
    String hosts = str(raw)
        .replaceAll("(?i)\\s+(on|at|venue|date|time|rsvp|please)\\b.*$", "")
        .replaceAll("\\s+", " ")
        .replaceAll("[,.;:]+$", "")
        .trim();
    if (hosts.length() > 180) hosts = hosts.substring(0, 180).trim();
    return hosts.matches(".*[A-Za-z].*") ? hosts : "";
  }

  private static String resolvePerson(String modelPerson, String title,
                                      String haystack, String hosts,
                                      List<String> people) {
    List<String> members = new ArrayList<>();
    if (people != null) {
      for (String name : people) {
        if (name != null && !name.isBlank()
            && !"Everyone".equalsIgnoreCase(name.trim())) {
          members.add(name.trim());
        }
      }
    }
    if (members.isEmpty()) return "Everyone";
    // The subject named in the event title wins over hosts/guests.
    for (String name : members) {
      if (memberIn(title, name)) return name;
    }
    String withoutHosts = removeHostClause(haystack, hosts);
    for (String name : members) {
      Pattern explicit = Pattern.compile(
          "(?i)\\b(?:for|student|patient|child|honoree|guest of honor)"
              + "\\s*[:\\-]?\\s*" + Pattern.quote(name)
              + "(?:'s|’s)?(?![A-Za-z])");
      Pattern possessiveEvent = Pattern.compile(
          "(?i)(?<![A-Za-z])" + Pattern.quote(name)
              + "(?:'s|’s)\\s+(?:birthday|party|appointment|recital|game|"
              + "graduation|shower|wedding|celebration|class|school|teacher|grade|team|practice|lesson)\\b");
      if (explicit.matcher(withoutHosts).find()
          || possessiveEvent.matcher(withoutHosts).find()) {
        return name;
      }
    }
    List<String> mentioned = new ArrayList<>();
    for (String name : members) {
      if (memberIn(withoutHosts, name)) mentioned.add(name);
    }
    String model = str(modelPerson);
    for (String name : members) {
      if (name.equalsIgnoreCase(model)) {
        // Model picked a host while the notice is clearly about one
        // other member: trust the notice.
        if (mentioned.size() == 1 && !mentioned.contains(name)
            && memberIn(hosts, name)) {
          return mentioned.get(0);
        }
        return name;
      }
    }
    return mentioned.size() == 1 ? mentioned.get(0) : "Everyone";
  }

  private static boolean memberIn(String text, String name) {
    if (text == null || text.isBlank() || name == null || name.isBlank()) {
      return false;
    }
    return Pattern.compile("(?i)(?<![A-Za-z])" + Pattern.quote(name.trim())
        + "(?:'s|’s)?(?![A-Za-z])").matcher(text).find();
  }

  private static String removeHostClause(String haystack, String hosts) {
    String text = haystack == null ? "" : haystack;
    text = text.replaceAll(
        "(?i)\\b(?:invited by|hosted by|organized by|organised by|"
            + "presented by|hosts?)\\s*[:\\-]?\\s*[^\\n|.;]*", " ");
    if (hosts != null && !hosts.isBlank()) {
      text = Pattern.compile(Pattern.quote(hosts), Pattern.CASE_INSENSITIVE)
          .matcher(text).replaceAll(" ");
    }
    return text;
  }

  private static String cleanTitle(String raw) {
    String title = str(raw)
        .replaceAll("\\s+", " ")
        .replaceAll("^[“\"']+|[”\"']+$", "")
        .replaceAll("[.,;:]+$", "")
        .trim();
    return title.length() > 180 ? title.substring(0, 180).trim() : title;
  }

  private static boolean isGenericTitle(String title) {
    String normalized = cleanTitle(title).toLowerCase(Locale.ROOT)
        .replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim();
    return List.of("", "event", "events", "invitation", "invite", "party",
        "bhajan", "celebration", "gathering", "function", "program",
        "programme", "reminder", "notice", "you are invited",
        "youre invited", "join us", "save the date", "birthday",
        "wedding", "reception", "meeting", "appointment")
        .contains(normalized);
  }

  private static String normalizeDate(String raw) {
    String date = str(raw);
    if (date.matches("^\\d{4}-\\d{2}-\\d{2}.*")) return date.substring(0, 10);
    String[] patterns = {"MMMM d, yyyy", "MMMM d yyyy", "MMM d, yyyy",
        "MM/dd/yyyy", "M/d/yyyy"};
    for (String pattern : patterns) {
      try {
        return LocalDate.parse(date.replaceAll("(?i)(\\d)(st|nd|rd|th)\\b", "$1"),
            java.time.format.DateTimeFormatter.ofPattern(pattern, Locale.US))
            .toString();
      } catch (Exception ignored) {
        // Try the next printed-date shape.
      }
    }
    return date;
  }

  private static boolean isValidDate(String date) {
    try {
      LocalDate.parse(date);
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  private static String normalizeTime(String raw) {
    String time = str(raw).toUpperCase(Locale.ROOT);
    Matcher m = Pattern.compile("^(\\d{1,2})(?::(\\d{2}))?(?::\\d{2})?\\s*(AM|PM)?$")
        .matcher(time);
    if (!m.matches()) return "";
    int hour = Integer.parseInt(m.group(1));
    int minute = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
    String ampm = m.group(3);
    if ("PM".equals(ampm) && hour < 12) hour += 12;
    if ("AM".equals(ampm) && hour == 12) hour = 0;
    if (hour > 23 || minute > 59) return "";
    return String.format(Locale.ROOT, "%02d:%02d", hour, minute);
  }

  private static boolean containsIgnoreCase(String text, String needle) {
    return text != null && needle != null && !needle.isBlank()
        && text.toLowerCase(Locale.ROOT)
            .contains(needle.toLowerCase(Locale.ROOT));
  }

  private static List<String> people(Object raw) {
    List<String> out = new ArrayList<>();
    if (raw instanceof List<?> list) {
      for (Object item : list) {
        String name = str(item);
        if (!name.isBlank()) out.add(name);
      }
    }
    return out;
  }

  private static String str(Object value) {
    return value == null ? "" : String.valueOf(value).trim();
  }

  private static ApiException error(HttpStatus status, String message) {
    return new ApiException(status, message);
  }

  // Clearer failure for the UI: plain-language message plus a stable
  // reason code and whether trying again could help.
  private static ApiException error(
      HttpStatus status, String message, String reason, boolean retryable) {
    return new ApiException(status, message, reason, retryable);
  }
}
