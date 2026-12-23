package com.familyboard.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class BoardItemDtos {
  private BoardItemDtos() {}

  public record CreateBoardItemRequest(
      @NotBlank(message = "Give it a title") @Size(max = 512) String title,
      @Size(max = 40) String person,
      @Size(max = 512) String hosts,
      @Size(max = 40) String category,
      LocalDate date,
      LocalTime time,
      @Size(max = 255) String location,
      @Size(max = 255) String amount,
      @Size(max = 255) String actionNeeded,
      String assignedTo,
      Boolean done,
      @Size(max = 2000) String sourceText,
      @Size(max = 40) String source,
      @Size(max = 40) String sourceMember,
      @DecimalMin("0.0") @DecimalMax("1.0") Double confidence) {}

  /**
   * Partial-update DTO. Setters record which fields were present so the
   * service can distinguish "leave unchanged" from explicit null/blank
   * "clear this optional field", as required by the OpenAPI contract.
   */
  public static class UpdateBoardItemRequest {
    private final Set<String> present = new HashSet<>();
    private String title;
    private String person;
    private String hosts;
    private String category;
    private String date;
    private String time;
    private String location;
    private String amount;
    private String actionNeeded;
    private String assignedTo;

    public boolean has(String field) { return present.contains(field); }
    public String getTitle() { return title; }
    public void setTitle(String title) { present.add("title"); this.title = title; }
    public String getPerson() { return person; }
    public void setPerson(String person) { present.add("person"); this.person = person; }
    public String getHosts() { return hosts; }
    public void setHosts(String hosts) { present.add("hosts"); this.hosts = hosts; }
    public String getCategory() { return category; }
    public void setCategory(String category) { present.add("category"); this.category = category; }
    public String getDate() { return date; }
    public void setDate(String date) { present.add("date"); this.date = date; }
    public String getTime() { return time; }
    public void setTime(String time) { present.add("time"); this.time = time; }
    public String getLocation() { return location; }
    public void setLocation(String location) { present.add("location"); this.location = location; }
    public String getAmount() { return amount; }
    public void setAmount(String amount) { present.add("amount"); this.amount = amount; }
    public String getActionNeeded() { return actionNeeded; }
    public void setActionNeeded(String actionNeeded) {
      present.add("actionNeeded"); this.actionNeeded = actionNeeded;
    }
    public String getAssignedTo() { return assignedTo; }
    public void setAssignedTo(String assignedTo) {
      present.add("assignedTo"); this.assignedTo = assignedTo;
    }
  }

  public record AssignBoardItemRequest(String assignedTo) {}

  public record BoardItemResponse(
      UUID id,
      UUID familyId,
      String title,
      String person,
      String hosts,
      String category,
      LocalDate date,
      LocalTime time,
      String location,
      String amount,
      String actionNeeded,
      String assignedTo,
      boolean done,
      Instant doneAt,
      String sourceText,
      String source,
      String sourceMember,
      Double confidence) {}
}
