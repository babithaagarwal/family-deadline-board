package com.familyboard.repository;

import com.familyboard.model.OAuthStateToken;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OAuthStateTokenRepository
    extends JpaRepository<OAuthStateToken, UUID> {
  Optional<OAuthStateToken> findByTokenHash(String tokenHash);
}
