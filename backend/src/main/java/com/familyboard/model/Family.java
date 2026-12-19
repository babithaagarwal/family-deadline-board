package com.familyboard.model;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.*;
import java.util.*;
@Entity
public class Family {
  @Id public UUID id = UUID.randomUUID();
  public String name;
  @Column(unique=true) public String inviteCode;
  public String recoveryEmail;
  // Family member names as a JSON array, e.g. ["Mom","Dad","Kid"].
  // Null on boards created before members were asked at create time;
  // BoardController derives + persists them from existing items/photos
  // on first join/read (migration), so those boards keep their names.
  @JsonIgnore
  @Column(length=4000)
  public String membersJson;
  // One-time repair flag: the original Agarwal Pariwar board migrated
  // with only the names found on its items (just "Aarushi"), so
  // BoardController restores its four members once, then sets this so
  // later Menu edits (including removals) stick. Null on old rows.
  @JsonIgnore
  @Column(columnDefinition = "boolean default false")
  public Boolean membersRestored = Boolean.FALSE;
  // Parsed members, populated before every API response.
  @Transient
  public List<String> members = List.of();
  // Google OAuth refresh token for read-only Gmail/Calendar sync.
  // Server-side only: never serialized in API responses.
  @JsonIgnore
  @Column(length=2048)
  public String googleRefreshToken;
  // Which Google sources were granted at connect time, comma-separated:
  // "gmail", "calendar", or "gmail,calendar". Server-side only.
  @JsonIgnore
  public String googleSources;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  // Members stored in membersJson; empty when unset/unparseable.
  public List<String> storedMembers() {
    if (membersJson == null || membersJson.isBlank()) return List.of();
    try {
      List<String> parsed = MAPPER.readValue(membersJson,
          new TypeReference<List<String>>() {});
      return parsed == null ? List.of() : parsed;
    } catch (Exception e) {
      return List.of();
    }
  }

  public void applyMembers(List<String> names) {
    members = names == null ? List.of() : List.copyOf(names);
    try {
      membersJson = MAPPER.writeValueAsString(members);
    } catch (Exception e) {
      membersJson = "[]";
    }
  }
}
