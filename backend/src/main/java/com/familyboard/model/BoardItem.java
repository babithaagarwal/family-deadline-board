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
  public String category; // school|appointment|bill|coupon|signup|event|other
  public LocalDate date;
  public LocalTime time;
  public String location;
  public String amount;
  public String actionNeeded;
  public String assignedTo;
  public boolean done;
  public boolean reminderDayBeforeSent;
  public boolean reminderMorningSent;
  public String sourceText;
  public Double confidence;
}
