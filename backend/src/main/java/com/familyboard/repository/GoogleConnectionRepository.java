package com.familyboard.repository;

import com.familyboard.model.GoogleConnection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GoogleConnectionRepository
    extends JpaRepository<GoogleConnection, UUID> {
  List<GoogleConnection> findByFamilyIdOrderByMemberNameAsc(UUID familyId);
  Optional<GoogleConnection> findByFamilyIdAndMemberNameIgnoreCase(
      UUID familyId, String memberName);
  Optional<GoogleConnection> findByFamilyIdAndGoogleAccountIgnoreCase(
      UUID familyId, String googleAccount);
  // Hourly server-side sync iterates every member connection.
  List<GoogleConnection> findByRefreshTokenIsNotNull();
}
