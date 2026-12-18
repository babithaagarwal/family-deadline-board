package com.familyboard.service;
import com.familyboard.model.Family;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;

// Sends the family code to the recovery email via Resend's HTTP API.
// No SDK dependency: one POST with java.net.http.HttpClient.
// Requires RESEND_API_KEY in the environment; MAIL_FROM defaults to
// Resend's onboarding sender (works for testing; verify a domain in
// Resend and set MAIL_FROM for production sending).
@Service
public class RecoveryMailService {
  private static final Logger log = LoggerFactory.getLogger(RecoveryMailService.class);
  private final String apiKey;
  private final String mailFrom;
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10)).build();

  public RecoveryMailService(
      @Value("${RESEND_API_KEY:}") String apiKey,
      @Value("${MAIL_FROM:Family Board <onboarding@resend.dev>}") String mailFrom) {
    this.apiKey = apiKey;
    this.mailFrom = mailFrom;
  }

  public void sendFamilyCode(Family family) {
    String name = family.name == null || family.name.isBlank() ? "your family" : family.name;
    String subject = "Your Family Board code";
    String text = "Hi,\n\nThe family code for " + name + " is: " + family.inviteCode
        + "\n\nOpen https://family-deadline-board.vercel.app/ and choose "
        + "\"Log in with code\" to get back to your board.\n\n"
        + "If you did not request this, you can ignore this email.";
    sendEmail(family.recoveryEmail, subject, text);
  }

  // Generic sender reused by recovery + reminders. Returns true only when
  // Resend accepts the email, so callers can mark reminders sent safely.
  public boolean sendEmail(String to, String subject, String text) {
    if (apiKey == null || apiKey.isBlank()) {
      log.warn("RESEND_API_KEY is not set; cannot send email to {}", to);
      return false;
    }
    if (to == null || to.isBlank()) return false;
    String json = "{\"from\":\"" + esc(mailFrom) + "\",\"to\":[\"" + esc(to)
        + "\"],\"subject\":\"" + esc(subject) + "\",\"text\":\"" + esc(text) + "\"}";
    try {
      HttpRequest req = HttpRequest.newBuilder()
          .uri(URI.create("https://api.resend.com/emails"))
          .timeout(Duration.ofSeconds(15))
          .header("Authorization", "Bearer " + apiKey)
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(json))
          .build();
      HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
      if (res.statusCode() >= 300) {
        log.warn("Resend email failed with status {} (subject: {})", res.statusCode(), subject);
        return false;
      }
      log.info("Email sent via Resend to {} (subject: {})", to, subject);
      return true;
    } catch (Exception e) {
      log.warn("Resend email failed (subject: {}): {}", subject, e.getMessage());
      return false;
    }
  }

  private static String esc(String s) {
    if (s == null) return "";
    return s.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r");
  }
}
