package com.familyboard.mapper;

import com.familyboard.dto.RoutineDtos.RoutineResponse;
import com.familyboard.model.Routine;

public final class RoutineMapper {
  private RoutineMapper() {}

  public static RoutineResponse toResponse(Routine routine) {
    return new RoutineResponse(
        routine.id, routine.familyId, routine.title, routine.person,
        routine.kind, routine.schedule, routine.daysOfWeek, routine.time,
        routine.reminder, routine.lastDoneDate, routine.streak);
  }
}
