package com.familyboard.repository;
import com.familyboard.model.PushSubscription;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, UUID> {
  List<PushSubscription> findByFamilyId(UUID familyId);
  Optional<PushSubscription> findByEndpoint(String endpoint);
  void deleteByEndpoint(String endpoint);
}
