package com.familyboard.model;
import jakarta.persistence.*;
import java.util.UUID;

// One family member's avatar photo, stored as a small JPEG data URL
// (frontend downscales to 200x200 before upload, so ~10-40KB).
@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"familyId", "person"}))
public class MemberPhoto {
  @Id public UUID id = UUID.randomUUID();
  public UUID familyId;
  public String person;
  @Column(length = 300000) public String photo;
}
