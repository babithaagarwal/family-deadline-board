package com.familyboard.model;
import jakarta.persistence.*;
import java.time.*;
import java.util.UUID;
@Entity
public class BoardItem {
  @Id public UUID id = UUID.randomUUID();
  public UUID familyId;
  public String title;
  public String person;
  public String category; // school|appointment|bill|coupon|signup|event|shopping|other
  public LocalDate date; // null for shopping-list items (no date, no reminders)
  public LocalTime time;
  public String location;
  public String amount;
  public String actionNeeded;
  public String assignedTo; // comma-separated member names, or "Everyone"
  public boolean done;
  // When the item was checked off (null while open / undone). Bought
  // shopping items are auto-deleted once this is over 24 hours old.
  public Instant doneAt;
  // Wrapper Boolean, not primitive: rows that predate these columns hold
  // NULL, and Hibernate cannot read NULL into a primitive boolean (500s).
  @Column(columnDefinition = "boolean default false")
  public Boolean reminderDayBeforeSent = Boolean.FALSE;
  @Column(columnDefinition = "boolean default false")
  public Boolean reminderMorningSent = Boolean.FALSE;
  public String sourceText;
  // Where it came from: gmail|calendar for Google-synced items, else null.
  // Past synced items auto-delete daily; manual items never do.
  public String source;
  public Double confidence;
}
