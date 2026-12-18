package com.familyboard.controller;
import com.familyboard.model.*;
import com.familyboard.repository.*;
import com.familyboard.service.RecoveryMailService;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/api")
public class BoardController {
  private final BoardItemRepository items; private final FamilyRepository families;
  private final RecoveryMailService recoveryMail;
  public BoardController(BoardItemRepository i, FamilyRepository f, RecoveryMailService r){items=i;families=f;recoveryMail=r;}
  @PostMapping("/families") public Family createFamily(@RequestBody Family fam){
    fam.id = UUID.randomUUID();
    fam.inviteCode = UUID.randomUUID().toString().substring(0,8).toUpperCase();
    fam.recoveryEmail = normalizeEmail(fam.recoveryEmail);
    fam.googleRefreshToken = null;
    fam.googleSources = null;
    return families.save(fam);
  }
  // Email the family code to the recovery address on file. Always returns
  // the same generic message so callers cannot probe which emails exist.
  @PostMapping("/families/recover") public Map<String,String> recover(@RequestBody Map<String,String> body){
    String email = normalizeEmail(body.get("email"));
    if (email != null) {
      families.findFirstByRecoveryEmailIgnoreCase(email)
          .ifPresent(recoveryMail::sendFamilyCode);
    }
    return Map.of("message",
        "If that email is on file for a family board, we've emailed the family code to it.");
  }
  private static String normalizeEmail(String email){
    if (email == null || email.isBlank()) return null;
    return email.trim().toLowerCase();
  }
  @GetMapping("/families/join/{code}") public Family join(@PathVariable String code){
    return families.findByInviteCode(code.toUpperCase()).orElseThrow();
  }
  // Attach (or update) the recovery email on an existing board, e.g. one
  // created before email recovery existed. Blank clears it.
  @PatchMapping("/families/{familyId}/recovery-email") public Family setRecoveryEmail(
      @PathVariable UUID familyId, @RequestBody Map<String,String> body){
    Family fam = families.findById(familyId).orElseThrow();
    fam.recoveryEmail = normalizeEmail(body.get("email"));
    return families.save(fam);
  }
  @GetMapping("/families/{familyId}/items") public List<BoardItem> list(@PathVariable UUID familyId){
    return items.findByFamilyIdOrderByDateAscTimeAsc(familyId);
  }
  @PostMapping("/families/{familyId}/items") public BoardItem add(@PathVariable UUID familyId,@RequestBody BoardItem item){
    item.familyId=familyId; return items.save(item);
  }
  @PatchMapping("/items/{id}/assign") public BoardItem assign(@PathVariable UUID id,@RequestBody Map<String,String> body){
    BoardItem item=items.findById(id).orElseThrow(); item.assignedTo=body.get("assignedTo"); return items.save(item);
  }
  @PatchMapping("/items/{id}/done") public BoardItem done(@PathVariable UUID id){
    BoardItem item=items.findById(id).orElseThrow(); item.done=!item.done; return items.save(item);
  }
  @DeleteMapping("/items/{id}") public void delete(@PathVariable UUID id){
    items.deleteById(id);
  }
}
