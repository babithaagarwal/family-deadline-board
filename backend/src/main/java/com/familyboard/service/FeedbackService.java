package com.familyboard.service;

import com.familyboard.dto.IntegrationDtos.FeedbackRequest;
import com.familyboard.dto.IntegrationDtos.FeedbackResponse;
import com.familyboard.exception.ApiException;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Feedback use case. The recipient is private deployment configuration
 * (FEEDBACK_TO), never a client-supplied address or a value compiled
 * into the public repository.
 */
@Service
public class FeedbackService {
  private static final int MAX_MESSAGE = 2000;
  private static final int MAX_NAME = 100;
  private static final int MAX_EMAIL = 254;
  private static final Pattern EMAIL =
      Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

  private final RecoveryMailService mail;
  private final String feedbackTo;

  public FeedbackService(RecoveryMailService mail,
                         @Value("${FEEDBACK_TO:}") String feedbackTo) {
    this.mail = mail;
    this.feedbackTo = feedbackTo == null ? "" : feedbackTo.trim();
  }

  public FeedbackResponse send(FeedbackRequest request) {
    if (request == null || request.message() == null
        || request.message().isBlank()) {
      throw ApiException.badRequest("Write your message first");
    }
    String message = request.message().trim();
    String name = request.name() == null ? "" : request.name().trim();
    String email = request.email() == null ? "" : request.email().trim();
    if (message.length() > MAX_MESSAGE) {
      throw ApiException.badRequest("Please keep it under 2,000 characters");
    }
    if (name.length() > MAX_NAME) {
      throw ApiException.badRequest("Name is too long");
    }
    if (!email.isEmpty()
        && (email.length() > MAX_EMAIL || !EMAIL.matcher(email).matches())) {
      throw ApiException.badRequest("That email doesn't look right");
    }
    if (feedbackTo.isBlank()) {
      throw ApiException.serviceUnavailable(
          "Couldn't send just now — please try again in a bit");
    }
    String subject = "SnapNudge feedback"
        + (name.isEmpty() ? "" : " from " + name);
    String text = "New SnapNudge feedback\n\n"
        + "Name: " + (name.isEmpty() ? "(not given)" : name) + "\n"
        + "Reply email: " + (email.isEmpty() ? "(not given)" : email) + "\n\n"
        + message + "\n";
    if (!mail.sendEmail(feedbackTo, subject, text)) {
      throw ApiException.serviceUnavailable(
          "Couldn't send just now — please try again in a bit");
    }
    return new FeedbackResponse(true);
  }
}
