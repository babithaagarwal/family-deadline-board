package com.familyboard.controller;

import com.familyboard.dto.BoardItemDtos.AssignBoardItemRequest;
import com.familyboard.dto.BoardItemDtos.BoardItemResponse;
import com.familyboard.dto.BoardItemDtos.CreateBoardItemRequest;
import com.familyboard.dto.BoardItemDtos.UpdateBoardItemRequest;
import com.familyboard.service.BoardItemService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapter only; item rules live in BoardItemService. */
@RestController
@RequestMapping("/api")
public class BoardItemController {
  private final BoardItemService items;

  public BoardItemController(BoardItemService items) {
    this.items = items;
  }

  @GetMapping("/families/{familyId}/items")
  public List<BoardItemResponse> list(@PathVariable UUID familyId) {
    return items.list(familyId);
  }

  @PostMapping("/families/{familyId}/items")
  public ResponseEntity<BoardItemResponse> create(
      @PathVariable UUID familyId,
      @Valid @RequestBody CreateBoardItemRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(items.create(familyId, request));
  }

  @PatchMapping("/items/{itemId}")
  public BoardItemResponse update(
      @PathVariable UUID itemId,
      @RequestBody UpdateBoardItemRequest request) {
    return items.update(itemId, request);
  }

  @PatchMapping("/items/{itemId}/assign")
  public BoardItemResponse assign(
      @PathVariable UUID itemId,
      @RequestBody AssignBoardItemRequest request) {
    return items.assign(itemId, request == null ? null : request.assignedTo());
  }

  @PatchMapping("/items/{itemId}/done")
  public BoardItemResponse toggleDone(@PathVariable UUID itemId) {
    return items.toggleDone(itemId);
  }

  @DeleteMapping("/items/{itemId}")
  public ResponseEntity<Void> delete(@PathVariable UUID itemId) {
    items.delete(itemId);
    return ResponseEntity.noContent().build();
  }
}
