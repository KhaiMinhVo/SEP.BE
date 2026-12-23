package com.influencermatch.backend.copilot.adapters.commercial;

import com.influencermatch.backend.copilot.dto.CopilotFactDto;
import java.util.*;

final class CommercialResponseValidator {
  // Only reorder backend-generated conclusions. Never display unverified provider prose.
  static List<CopilotFactDto> ordered(String answer,List<CopilotFactDto> facts) {
    if (answer==null || answer.isBlank()) return List.of();
    var known=new LinkedHashMap<String,CopilotFactDto>();
    facts.forEach(f->known.put(f.id(),f));
    var ordered=new ArrayList<CopilotFactDto>();
    for (String id:answer.split(",",-1)) {
      var fact=known.remove(id.trim());
      if (fact==null) return List.of();
      ordered.add(fact);
    }
    return known.isEmpty()?ordered:List.of();
  }
}
