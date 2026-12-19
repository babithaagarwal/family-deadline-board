package com.familyboard.repository;
import com.familyboard.model.Routine;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface RoutineRepository extends JpaRepository<Routine,UUID>{
  List<Routine> findByFamilyIdOrderByTimeAscTitleAsc(UUID familyId);
}
