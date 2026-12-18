package com.familyboard.controller;
import com.familyboard.model.*;
import com.familyboard.repository.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/api")
public class BoardController {
  private final BoardItemRepository items; private final FamilyRepository families;
  public BoardController(BoardItemRepository i, FamilyRepository f){items=i;families=f;}
  @PostMapping("/families") public Family createFamily(@RequestBody Family fam){
    fam.inviteCode = UUID.randomUUID().toString().substring(0,8).toUpperCase();
    return families.save(fam);
  }
  @GetMapping("/families/join/{code}") public Family join(@PathVariable String code){
    return families.findByInviteCode(code.toUpperCase()).orElseThrow();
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
