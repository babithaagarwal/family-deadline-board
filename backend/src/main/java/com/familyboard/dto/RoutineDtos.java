package com.familyboard.dto;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class RoutineDtos {
  private RoutineDtos() {}

  /** Create/patch DTO with field-presence tracking for partial edits. */
  public static class RoutineRequest {
    private final Set<String> present = new HashSet<>();
    private String title;
    private String person;
    private String kind;
    private String schedule;
    private Object daysOfWeek;
    private String time;
    private Boolean reminder;

    public boolean has(String field) { return present.contains(field); }
    public String getTitle() { return title; }
    public void setTitle(String title) { present.add("title"); this.title = title; }
    public String getPerson() { return person; }
    public void setPerson(String person) { present.add("person"); this.person = person; }
    public String getKind() { return kind; }
    public void setKind(String kind) { present.add("kind"); this.kind = kind; }
    public String getSchedule() { return schedule; }
    public void setSchedule(String schedule) { present.add("schedule"); this.schedule = schedule; }
    public Object getDaysOfWeek() { return daysOfWeek; }
    public void setDaysOfWeek(Object daysOfWeek) {
      present.add("daysOfWeek"); this.daysOfWeek = daysOfWeek;
    }
    public String getTime() { return time; }
    public void setTime(String time) { present.add("time"); this.time = time; }
    public Boolean getReminder() { return reminder; }
    public void setReminder(Boolean reminder) {
      present.add("reminder"); this.reminder = reminder;
    }
  }

  public record TickRoutineRequest(LocalDate date) {}

  public record RoutineResponse(
      UUID id,
      UUID familyId,
      String title,
      String person,
      String kind,
      String schedule,
      String daysOfWeek,
      LocalTime time,
      Boolean reminder,
      LocalDate lastDoneDate,
      Integer streak) {}
}
