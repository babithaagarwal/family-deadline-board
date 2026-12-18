package com.familyboard.controller;
import com.familyboard.service.RecoveryMailService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.regex.Pattern;

// In-app feedback box: Help & suggestions messages are emailed to
// Babitha via the existing Resend service. The recipient is fixed
// server-side, so this endpoint can never be used to mail anyone else.
@RestController @RequestMapping("/api/feedback")
public class FeedbackController {
  private static final String FEEDBACK_TO = "lr.babitha@gmail.com";
  private static final int MAX_MESSAGE = 2000;
  private static final int MAX_NAME = 100;
  private static final int MAX_EMAIL = 254;
  private static final Pattern EMAIL =
      Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

  private final RecoveryMailService mail;

  public FeedbackController(RecoveryMailService mail) {
    this.mail = mail;
  }

  // Body: {message, name?, email?} — message required.
  @PostMapping
  public ResponseEntity<Map<String, Object>> send(
      @RequestBody(required = false) Map<String, Object> body) {
    if (body == null) {
      return ResponseEntity.badRequest().body(Map.of("error", "Write your message first"));
    }
    String message = str(body.get("message"));
    String name = str(body.get("name"));
    String email = str(body.get("email"));
    if (message == null || message.isBlank()) {
      return ResponseEntity.badRequest().body(Map.of("error", "Write your message first"));
    }
    message = message.trim();
    name = name == null ? "" : name.trim();
    email = email == null ? "" : email.trim();
    if (message.length() > MAX_MESSAGE) {
      return ResponseEntity.badRequest()
          .body(Map.of("error", "Please keep it under 2,000 characters"));
    }
    if (name.length() > MAX_NAME) {
      return ResponseEntity.badRequest().body(Map.of("error", "Name is too long"));
    }
    if (!email.isEmpty()
        && (email.length() > MAX_EMAIL || !EMAIL.matcher(email).matches())) {
      return ResponseEntity.badRequest()
          .body(Map.of("error", "That email doesn't look right"));
    }
    String subject = "SnapNudge feedback"
        + (name.isEmpty() ? "" : " from " + name);
    String text = "New SnapNudge feedback\n\n"
        + "Name: " + (name.isEmpty() ? "(not given)" : name) + "\n"
        + "Reply email: " + (email.isEmpty() ? "(not given)" : email) + "\n\n"
        + message + "\n";
    if (!mail.sendEmail(FEEDBACK_TO, subject, text)) {
      return ResponseEntity.status(503)
          .body(Map.of("error", "Couldn't send just now — please try again in a bit"));
    }
    return ResponseEntity.ok(Map.of("sent", true));
  }

  private static String str(Object value) {
    return value == null ? null : String.valueOf(value);
  }
}
