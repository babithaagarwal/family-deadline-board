package com.familyboard.controller;

import com.familyboard.dto.IntegrationDtos.FeedbackRequest;
import com.familyboard.dto.IntegrationDtos.FeedbackResponse;
import com.familyboard.service.FeedbackService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapter only; feedback rules live in FeedbackService. */
@RestController
@RequestMapping("/api/feedback")
public class FeedbackController {
  private final FeedbackService feedback;

  public FeedbackController(FeedbackService feedback) {
    this.feedback = feedback;
  }

  @PostMapping
  public FeedbackResponse send(
      @RequestBody(required = false) FeedbackRequest request) {
    return feedback.send(request);
  }
}
