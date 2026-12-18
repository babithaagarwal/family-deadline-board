package com.familyboard.repository;
import com.familyboard.model.BoardItem;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.*;
public interface BoardItemRepository extends JpaRepository<BoardItem,UUID>{
  List<BoardItem> findByFamilyIdOrderByDateAscTimeAsc(UUID familyId);
  List<BoardItem> findByDoneFalseAndDateBetween(LocalDate from, LocalDate to);
}
