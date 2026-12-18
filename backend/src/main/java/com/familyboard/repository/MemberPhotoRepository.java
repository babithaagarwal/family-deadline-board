package com.familyboard.repository;
import com.familyboard.model.MemberPhoto;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface MemberPhotoRepository extends JpaRepository<MemberPhoto, UUID> {
  List<MemberPhoto> findByFamilyId(UUID familyId);
  Optional<MemberPhoto> findByFamilyIdAndPerson(UUID familyId, String person);
  void deleteByFamilyIdAndPerson(UUID familyId, String person);
}
