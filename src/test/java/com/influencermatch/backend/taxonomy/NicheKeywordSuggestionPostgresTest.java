package com.influencermatch.backend.taxonomy;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.influencermatch.backend.support.PostgresApiTestSupport;
import com.influencermatch.backend.taxonomy.dto.KeywordSuggestionRequest;
import com.influencermatch.backend.taxonomy.service.NicheKeywordSuggestionService;
import com.influencermatch.backend.user.enums.Role;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;

class NicheKeywordSuggestionPostgresTest extends PostgresApiTestSupport {
  @MockBean NicheKeywordSuggestionService suggestions;

  @Test
  void managersGetSuggestionsWithoutCreatingOrUpdatingAnIndustry() throws Exception {
    when(suggestions.suggest(any())).thenReturn(List.of("review mỹ phẩm", "skincare"));
    long count = jdbc.queryForObject("select count(*) from crawl_field", Long.class);
    for (Role role : List.of(Role.ADMIN, Role.DATA_MANAGER)) {
      var result = call(account(role), post("/data/crawl-fields/suggest-keywords"),
          Map.of("name", "Làm đẹp", "description", "Chăm sóc da"), 200);
      assertThat(result.path("data").path("keywords").size()).isEqualTo(2);
    }
    assertThat(jdbc.queryForObject("select count(*) from crawl_field", Long.class)).isEqualTo(count);
    verify(suggestions, times(2)).suggest(new KeywordSuggestionRequest("Làm đẹp", "Chăm sóc da"));
  }

  @Test
  void guestsOtherRolesAndInvalidIndustryNeverCallAi() throws Exception {
    var body = Map.of("name", "Beauty");
    call(null, post("/data/crawl-fields/suggest-keywords"), body, 401);
    for (Role role : List.of(Role.BRAND, Role.CREATOR))
      call(account(role), post("/data/crawl-fields/suggest-keywords"), body, 403);
    call(account(Role.DATA_MANAGER), post("/data/crawl-fields/suggest-keywords"), Map.of("name", " "), 400);
    verifyNoInteractions(suggestions);
  }
}
