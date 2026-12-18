package com.familyboard.repository;
import com.familyboard.model.Family;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface FamilyRepository extends JpaRepository<Family,UUID>{
  Optional<Family> findByInviteCode(String inviteCode);
  Optional<Family> findFirstByRecoveryEmailIgnoreCase(String recoveryEmail);
}
