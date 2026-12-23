package com.influencermatch.backend.copilot.registry;

import com.influencermatch.backend.copilot.core.CopilotDomain;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class CopilotDomainRegistry {

  private final Map<CopilotDomain, CopilotDomainAdapter> adapters =
      new EnumMap<>(CopilotDomain.class);

  public CopilotDomainRegistry(List<CopilotDomainAdapter> discoveredAdapters) {
    if (discoveredAdapters != null) {
      for (CopilotDomainAdapter adapter : discoveredAdapters) {
        CopilotDomain domain = adapter.domain();
        if (domain == null || domain == CopilotDomain.UNSUPPORTED) {
          throw new IllegalStateException("Adapter cannot register UNSUPPORTED domain");
        }
        CopilotDomainAdapter existing = adapters.putIfAbsent(domain, adapter);
        if (existing != null) {
          throw new IllegalStateException("Duplicate Copilot adapter for domain: " + domain);
        }
      }
    }
  }

  public Optional<CopilotDomainAdapter> find(CopilotDomain domain) {
    if (domain == null || domain == CopilotDomain.UNSUPPORTED) {
      return Optional.empty();
    }
    return Optional.ofNullable(adapters.get(domain));
  }

  public Map<CopilotDomain, CopilotDomainMetadata> allMetadata() {
    Map<CopilotDomain, CopilotDomainMetadata> out = new EnumMap<>(CopilotDomain.class);
    adapters.forEach((domain, adapter) -> out.put(domain, adapter.metadata()));
    return Map.copyOf(out);
  }
}
