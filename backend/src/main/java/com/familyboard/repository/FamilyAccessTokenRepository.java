package com.familyboard.repository;

import com.familyboard.model.FamilyAccessToken;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FamilyAccessTokenRepository
    extends JpaRepository<FamilyAccessToken, UUID> {
  Optional<FamilyAccessToken> findByTokenHash(String tokenHash);
}
