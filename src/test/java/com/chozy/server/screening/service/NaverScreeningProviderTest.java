package com.chozy.server.screening.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.chozy.server.common.error.BusinessException;
import com.chozy.server.integration.external.MarketApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class NaverScreeningProviderTest {
  private static final LocalDate END = LocalDate.of(2026, 11, 10);
  private static final String HUB = "https://naverapihub.apigw.ntruss.com";
  private static final String AD = """
      {"relKeyword":"A","monthlyPcQcCnt":"< 10","monthlyMobileQcCnt":20,
       "compIdx":"중간","monthlyAvePcCtr":1,"monthlyAveMobileCtr":2.5,"plAvgDepth":4}
      """;
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final RestClient.Builder builder = RestClient.builder();
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final ObjectMapper mapper = new ObjectMapper();
  private final NaverScreeningProvider provider = new NaverScreeningProvider(new MarketApiClient(builder.build(),
      mapper, jdbc, Clock.systemUTC(), "cp", "nav", "a", "b", "c", "d", "e", "f", "g", true));

  @Test
  void batchesAndMatchesByTitleAndReservesShoppingAgainstHub() {
    when(jdbc.queryForObject(anyString(), eq(String.class), eq("nav"), eq("ad"), isNull(), eq("nav"), eq("ad")))
        .thenReturn("reserved");
    when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("nav"))).thenReturn(true);
    for (String api : List.of("shopping", "trend")) {
      when(jdbc.queryForObject(anyString(), eq(String.class), eq("nav"), eq(api), eq("hub"), eq("nav"), eq(api)))
          .thenReturn("reserved");
    }
    server.expect(requestTo("https://api.searchad.naver.com/keywordstool?hintKeywords=A%2CB&includeHintKeywords=1&showDetail=1"))
        .andRespond(withSuccess("{\"keywordList\":[" + AD + "," + AD.replace("\"A\"", "\"B\"") + "]}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(HUB + "/search-trend/v1/search"))
        .andExpect(jsonPath("$.keywordGroups.length()").value(2))
        .andExpect(jsonPath("$.startDate").value("2025-10-14"))
        .andRespond(withSuccess("""
            {"results":[{"title":"B","data":[]},{"title":"a","data":[{"period":"2026-11-10","ratio":11}]}]}
            """, MediaType.APPLICATION_JSON));
    server.expect(requestTo(HUB + "/shopping/v1/category/keywords"))
        .andExpect(jsonPath("$.category").value("50000000"))
        .andExpect(jsonPath("$.keyword[0].param[0]").value("a"))
        .andRespond(withSuccess("""
            {"results":[{"title":"a","data":[{"period":"2026-11-10","ratio":13}]}]}
            """, MediaType.APPLICATION_JSON));
    var data = provider.search(List.of("a", "B"), END).keywords();
    assertThat(data.get("a").ads().pcSearchCount()).isEqualTo(5);
    assertThat(data.get("a").ads().searchCountEstimated()).isTrue();
    assertThat(data.get("a").searchTrend().getFirst().value()).isEqualByComparingTo("11");
    assertThat(data.get("B").searchTrend()).isEmpty();
    assertThat(provider.shopping("a", "50000000", END).getFirst().value()).isEqualByComparingTo("13");
    server.verify();
  }

  @Test
  void limitsGroupSizeAndKeepsAdsWhenTrendBudgetIsReservedForOtherWork() throws Exception {
    var client = mock(MarketApiClient.class);
    var adapter = new NaverScreeningProvider(client);
    var words = List.of("A","B","C","D","E","F");
    var rows = mapper.createArrayNode();
    for (var word : words) rows.add(mapper.readTree(AD.replace("\"A\"", "\"" + word + "\"")));
    when(client.keywordBatch(anyList())).thenReturn(rows);
    when(client.screeningTrends(anyList(), eq(END))).thenThrow(new MarketApiClient.ScreeningTrendLimit());
    var result = adapter.search(words, END);
    assertThat(result.notice()).isNotBlank();
    assertThat(result.keywords()).hasSize(6);
    verify(client).keywordBatch(words.subList(0, 5));
    verify(client).keywordBatch(List.of("F"));
    verify(client, times(1)).screeningTrends(anyList(), any());
    assertThatThrownBy(() -> adapter.search(List.of("missing"), END))
        .isInstanceOf(BusinessException.class).hasMessage("S001");
  }

  @Test
  void missingSharedShoppingPolicyPreventsHttp() {
    assertThatThrownBy(() -> provider.shopping("a", "50000000", END))
        .isInstanceOf(BusinessException.class).hasMessage("S001");
    server.verify();
  }
}
