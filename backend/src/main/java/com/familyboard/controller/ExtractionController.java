package com.familyboard.controller;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
// TODO: call vision LLM server-side with the schema in docs/deployment-plan.md.
// Never auto-save: return the draft, frontend shows Confirm screen.
@RestController @RequestMapping("/api/extract")
public class ExtractionController {
  @PostMapping("/text") public Map<String,Object> fromText(@RequestBody Map<String,String> body){
    return Map.of("title","(draft)","sourceText",body.getOrDefault("text",""),"confidence",0.0,"needsConfirm",true);
  }
}
