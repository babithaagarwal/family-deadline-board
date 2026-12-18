package com.familyboard.model;
import jakarta.persistence.*;
import java.util.UUID;
@Entity
public class Family {
  @Id public UUID id = UUID.randomUUID();
  public String name;
  @Column(unique=true) public String inviteCode;
  public String recoveryEmail;
}
