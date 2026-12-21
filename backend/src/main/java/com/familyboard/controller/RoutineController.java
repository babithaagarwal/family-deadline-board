package com.familyboard.controller;

import com.familyboard.dto.RoutineDtos.RoutineRequest;
import com.familyboard.dto.RoutineDtos.RoutineResponse;
import com.familyboard.dto.RoutineDtos.TickRoutineRequest;
import com.familyboard.service.RoutineService;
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

/** HTTP adapter only; routine rules live in RoutineService. */
@RestController
@RequestMapping("/api")
public class RoutineController {
  private final RoutineService routines;

  public RoutineController(RoutineService routines) {
    this.routines = routines;
  }

  @GetMapping("/families/{familyId}/routines")
  public List<RoutineResponse> list(@PathVariable UUID familyId) {
    return routines.list(familyId);
  }

  @PostMapping("/families/{familyId}/routines")
  public ResponseEntity<RoutineResponse> create(
      @PathVariable UUID familyId, @RequestBody RoutineRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(routines.create(familyId, request));
  }

  @PatchMapping("/routines/{routineId}")
  public RoutineResponse update(
      @PathVariable UUID routineId, @RequestBody RoutineRequest request) {
    return routines.update(routineId, request);
  }

  @PatchMapping("/routines/{routineId}/tick")
  public RoutineResponse tick(
      @PathVariable UUID routineId,
      @RequestBody(required = false) TickRoutineRequest request) {
    return routines.tick(routineId, request == null ? null : request.date());
  }

  @DeleteMapping("/routines/{routineId}")
  public ResponseEntity<Void> delete(@PathVariable UUID routineId) {
    routines.delete(routineId);
    return ResponseEntity.noContent().build();
  }
}
