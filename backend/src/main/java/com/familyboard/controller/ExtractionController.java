package com.familyboard.controller;

import com.familyboard.dto.IntegrationDtos.ExtractPhotoRequest;
import com.familyboard.dto.IntegrationDtos.ExtractTextRequest;
import com.familyboard.service.ExtractionService;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapter only; extraction rules live in ExtractionService. */
@RestController
@RequestMapping("/api/extract")
public class ExtractionController {
  private final ExtractionService extraction;

  public ExtractionController(ExtractionService extraction) {
    this.extraction = extraction;
  }

  @PostMapping("/photo")
  public Map<String, Object> fromPhoto(
      @RequestBody ExtractPhotoRequest request) {
    return extraction.fromPhoto(request);
  }

  @PostMapping("/text")
  public Map<String, Object> fromText(
      @RequestBody ExtractTextRequest request) {
    return extraction.fromText(request);
  }
}
