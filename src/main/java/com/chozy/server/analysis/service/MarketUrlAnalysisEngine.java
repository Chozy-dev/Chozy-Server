package com.chozy.server.analysis.service;

import com.chozy.server.analysis.dto.ManualAnalysisInput;
import com.chozy.server.analysis.dto.UrlAnalyses.Option;
import com.chozy.server.analysis.dto.UrlAnalyses.UrlInput;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;

final class MarketUrlAnalysisEngine implements UrlAnalysisEngine {
  private final UrlProductCatalog catalog;
  private final MarketManualAnalysisEngine market;

  MarketUrlAnalysisEngine(UrlProductCatalog catalog, MarketManualAnalysisEngine market) {
    this.catalog = catalog;
    this.market = market;
  }

  @Override
  public ManualAnalysisEngine.Result analyze(long analysisId, UrlInput input) {
    var product = catalog.find(input.source(), input.productId()).orElseThrow();
    if (!product.name().equals(input.productName())) throw new IllegalStateException("Product changed");
    Option option = input.selectedOptionId() == null ? null : product.options().stream()
        .filter(o -> o.optionId().equals(input.selectedOptionId())).findFirst().orElseThrow();
    var price = option == null ? product.basePrice() : option.price();
    if (price == null || product.shippingFee() == null) throw new IllegalStateException("Missing supplier costs");
    var query = MarketManualAnalysisEngine.comparisonName(product.name(), option == null ? null : option.optionName());
    var result = market.analyze(analysisId, new ManualAnalysisInput(query, price, product.shippingFee(),
        false, null, input.keyword()));
    var snapshot = result.snapshot();
    var item = snapshot.putObject("product").put("productName", product.name()).put("productId", input.productId())
        .put("productImageUrl", product.imageUrl()).put("supplierName", product.seller())
        .put("purchaseUrl", input.resolvedUrl()).put("isAffiliateLink", false);
    if (option != null) {
      item.putObject("selectedOption").put("optionId", option.optionId()).put("optionName", option.optionName())
          .put("price", price).put("stockQuantity", option.stockQuantity());
    }
    var internal = snapshot.withObjectProperty("internalDiagnosis");
    internal.withObjectProperty("profitability").put("wholesalePrice", price)
        .put("shippingFee", product.shippingFee()).put("shippingPaymentType", product.shippingPayment());
    snapshot.withObjectProperty("investmentSimulation").put("platform", "COUPANG")
        .put("sellingPriceStep", 100).put("conversionRate", 2);
    updateStock(snapshot, option == null ? product.stock() : option.stockQuantity());
    snapshot.withArray("unavailableFeatures").add("SUPPLY_STABILITY").add("SUPPLIER_RELIABILITY");
    item.putArray("notices").add("수집된 상품 정보 기준입니다. 판매 전 공급처에서 가격 정책과 재고를 확인해 주세요.");
    return result;
  }

  static void updateStock(ObjectNode snapshot, BigDecimal stock) {
    var supply = snapshot.withObjectProperty("internalDiagnosis").putObject("supplyStability");
    boolean unlimited = stock != null && stock.compareTo(BigDecimal.valueOf(9999)) == 0;
    supply.put("stockQuantity", unlimited ? null : stock).put("isUnlimitedStock", unlimited)
        .put("notice", "공급 안정성 점수는 추적 이력이 필요합니다.");
  }
}
