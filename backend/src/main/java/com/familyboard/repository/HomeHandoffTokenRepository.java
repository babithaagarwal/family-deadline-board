package com.familyboard.repository;

import com.familyboard.model.HomeHandoffToken;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HomeHandoffTokenRepository
    extends JpaRepository<HomeHandoffToken, UUID> {
  Optional<HomeHandoffToken> findByTokenHash(String tokenHash);
  List<HomeHandoffToken> findByFamilyId(UUID familyId);
}
