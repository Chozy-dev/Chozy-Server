package com.chozy.server.analysis.service;

import static org.mockito.Mockito.*;
import static java.math.BigDecimal.*;

import com.chozy.server.analysis.dto.UrlAnalyses.Option;
import com.chozy.server.integration.external.MarketApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@TestConfiguration(proxyBeanMethods = false)
public class TrackingMarketFixture {
  @Bean
  UrlProductCatalog initialCatalog() {
    return (source, key) -> Optional.of(new UrlProductCatalog.Product("물병", List.of(
        new Option("01", "빨강", valueOf(1000), valueOf(2))), valueOf(1000), ZERO, "FREE", null, null, null));
  }

  @Bean
  MarketManualAnalysisEngine fixtureMarket(ObjectMapper mapper, Clock clock) throws Exception {
    var client = mock(MarketApiClient.class);
    when(client.keywords(anyString())).thenReturn(mapper.readTree("""
        [{"relKeyword":"물병","monthlyPcQcCnt":500,"monthlyMobileQcCnt":800,"compIdx":"중간"}]
        """));
    when(client.products(anyString())).thenReturn(mapper.createArrayNode());
    when(client.trend(anyString(), any(), any(), anyString())).thenReturn(mapper.createArrayNode());
    return new MarketManualAnalysisEngine(client, mapper, clock);
  }

  @Bean
  UrlAnalysisEngine urlEngine(UrlProductCatalog catalog, MarketManualAnalysisEngine market) {
    return new MarketUrlAnalysisEngine(catalog, market);
  }
}
