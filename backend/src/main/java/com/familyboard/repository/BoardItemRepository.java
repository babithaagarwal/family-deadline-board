package com.familyboard.repository;
import com.familyboard.model.BoardItem;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.*;
import java.util.*;
public interface BoardItemRepository extends JpaRepository<BoardItem,UUID>{
  List<BoardItem> findByFamilyIdOrderByDateAscTimeAsc(UUID familyId);
  List<BoardItem> findByDoneFalseAndDateBetween(LocalDate from, LocalDate to);
  List<BoardItem> findByCategoryAndDoneTrueAndDoneAtBefore(String category, Instant before);
  List<BoardItem> findByCategoryAndDoneTrueAndDoneAtIsNull(String category);
  List<BoardItem> findBySourceInAndDateBefore(List<String> sources, LocalDate date);
  List<BoardItem> findBySourceIn(List<String> sources);
  List<BoardItem> findByDateBefore(LocalDate date);
}
