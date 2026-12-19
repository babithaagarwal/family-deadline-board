package com.familyboard.model;
import jakarta.persistence.*;
import java.time.*;
import java.util.UUID;

// A repeating daily/weekly habit: medicine, vitamins, pregnancy care,
// kids' routines, exercise… Ticked once per scheduled day; the streak
// counts consecutive scheduled days ticked.
@Entity
public class Routine {
  @Id public UUID id = UUID.randomUUID();
  public UUID familyId;
  public String title;
  public String person; // member name, or "Everyone"
  public String kind; // medicine|vitamin|pregnancy|kids|habit|other
  public String schedule; // daily|weekly
  public String daysOfWeek; // weekly only: ISO days csv, 1=Mon … 7=Sun
  public LocalTime time; // reminder time (push, once per scheduled day)
  // Wrapper Booleans, not primitives: rows predating a column hold NULL
  // and Hibernate cannot read NULL into a primitive boolean (500s).
  @Column(columnDefinition = "boolean default true")
  public Boolean reminder = Boolean.TRUE;
  public LocalDate lastDoneDate; // last scheduled day ticked
  public Integer streak = 0; // consecutive scheduled days ticked
  public LocalDate lastReminderDate; // last day a reminder push went out
}
