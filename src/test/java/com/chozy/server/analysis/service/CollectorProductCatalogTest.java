package com.chozy.server.analysis.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.chozy.server.analysis.dto.AnalysisSource;
import com.chozy.server.analysis.dto.UrlAnalyses.*;
import com.chozy.server.common.error.BusinessException;
import com.chozy.server.integration.external.MarketApiClient;
import com.chozy.server.report.dto.ReportDetail;
import com.chozy.server.report.service.ReportInputDataProvider.Changes;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CollectorProductCatalogTest {
  @Test
  void rejectsMissingPartialStaleAndUnpricedOptions() throws Exception {
    var rows = mock(ResultSet.class);
    assertThatThrownBy(() -> CollectorProductCatalog.read(rows)).isInstanceOf(BusinessException.class);
    when(rows.next()).thenReturn(true, true, true, true, false);
    when(rows.getBoolean("sellable")).thenReturn(true);
    assertThatThrownBy(() -> CollectorProductCatalog.read(rows)).hasMessage("R003");
    when(rows.getBoolean("options_complete")).thenReturn(true);
    when(rows.getString("product_name")).thenReturn("상품");
    when(rows.getBigDecimal("shipping_fee")).thenReturn(BigDecimal.ZERO);
    when(rows.getObject("option_row")).thenReturn(1L);
    assertThatThrownBy(() -> CollectorProductCatalog.read(rows)).hasMessage("R003");
    when(rows.getBoolean("same_observation")).thenReturn(true);
    when(rows.getString("source_option_id")).thenReturn("001");
    when(rows.getString("status")).thenReturn("available");
    when(rows.getBigDecimal("price")).thenReturn(BigDecimal.TEN);
    assertThatThrownBy(() -> CollectorProductCatalog.read(rows)).hasMessage("R003");
    when(rows.getString("price_meaning")).thenReturn("final");
    when(rows.getString("price_confidence")).thenReturn("source_contract");
    var product = CollectorProductCatalog.read(rows).orElseThrow();
    assertThat(product.options().getFirst().optionId()).isEqualTo("001");
    assertThat(product.basePrice()).isEqualByComparingTo("10");
  }

  @Test
  void usesCurrentOptionPriceAndReplacesOnlyMarketFieldsOnEdit() throws Exception {
    var mapper = new ObjectMapper().findAndRegisterModules()
        .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    var client = mock(MarketApiClient.class);
    var engine = new MarketManualAnalysisEngine(client, mapper, Clock.systemUTC());
    var option = new Option("01", "500ml", BigDecimal.valueOf(3000), BigDecimal.TEN);
    var product = new UrlProductCatalog.Product("물병", List.of(option), null, BigDecimal.ZERO, "FREE", null, "seller", null);
    var url = new MarketUrlAnalysisEngine((source, id) -> Optional.of(product), engine);
    var input = new UrlInput(AnalysisSource.OWNERCLAN, "A", "original", "resolved", "물병", "병", "01");
    when(client.keywords(anyString())).thenReturn(mapper.readTree("""
        [{"relKeyword":"병","monthlyPcQcCnt":500,"monthlyMobileQcCnt":600,"compIdx":"높음"},
         {"relKeyword":"보틀","monthlyPcQcCnt":200,"monthlyMobileQcCnt":300,"compIdx":"낮음"}]
        """));
    when(client.products(anyString())).thenReturn(mapper.createArrayNode());
    when(client.trend(anyString(), any(), any(), anyString())).thenReturn(mapper.createArrayNode());
    var draft = url.analyze(7, input).snapshot();
    assertThat(draft.at("/product/selectedOption/optionId").asText()).isEqualTo("01");
    assertThat(draft.at("/internalDiagnosis/profitability/wholesalePrice").intValue()).isEqualTo(3000);
    verify(client).products("물병 500ml");
    var current = mapper.treeToValue(draft, ReportDetail.class);
    engine.refresh(current, draft, new Changes("보틀", null));
    assertThat(draft.at("/externalDiagnosis/monthlySearchCount").intValue()).isEqualTo(500);
    assertThat(draft.at("/externalDiagnosis/keyword").asText()).isEqualTo("보틀");
    assertThat(draft.at("/internalDiagnosis/supplyStability/stockQuantity").intValue()).isEqualTo(10);
    var before = draft.deepCopy();
    assertThatThrownBy(() -> engine.refresh(current, draft, new Changes("없는키워드", null))).hasMessage("R006");
    assertThat(draft).isEqualTo(before);
    var missing = new UrlInput(input.source(), "A", "original", "resolved", "물병", "병", "02");
    assertThatThrownBy(() -> url.analyze(8, missing)).isInstanceOf(java.util.NoSuchElementException.class);
  }
}
