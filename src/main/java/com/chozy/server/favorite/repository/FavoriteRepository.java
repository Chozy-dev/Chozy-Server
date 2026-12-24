package com.chozy.server.favorite.repository;

import com.chozy.server.analysis.dto.AnalysisSource;
import com.chozy.server.favorite.dto.Favorites.Counts;
import com.chozy.server.favorite.dto.Favorites.LatestSale;
import com.chozy.server.favorite.dto.Favorites.SaleResult;
import com.chozy.server.favorite.dto.Favorites.SelectedOption;
import com.chozy.server.favorite.dto.Favorites.Status;
import com.chozy.server.report.dto.ReportDetail;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@Profile({"database", "dbdev"})
public class FavoriteRepository {
  private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
  private static final String ACTIVE_REPORT_FAVORITES = """
      SELECT id, report_id, product_name, status, wholesale_price, shipping_fee, expected_selling_price,
             profit_per_unit, margin_rate, saved_score, saved_supply_score, saved_market_score,
             created_at, updated_at, status_updated_at, tracking_source, source_product_id, product_image_url,
             purchase_url, supplier_name, option_id, option_name, current_price, current_stock, current_score,
             current_supply_score, current_market_score, supply_at, market_at, market_price_at
      FROM chozy.member_favorites
      WHERE member_id = :member AND deleted_at IS NULL AND report_id IS NOT NULL
      """;

  private final JdbcClient jdbc;

  public FavoriteRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Counts counts(long memberId) {
    return jdbc.sql("""
        SELECT count(*) FILTER (WHERE status = 'INTERESTED') AS interested,
               count(*) FILTER (WHERE status = 'SELLING') AS selling
        FROM chozy.member_favorites WHERE member_id = :member AND deleted_at IS NULL
        """).param("member", memberId)
        .query((row, index) -> new Counts(row.getLong("interested"), row.getLong("selling"))).single();
  }

  public Optional<Entry> findByReport(long memberId, long reportId) {
    return jdbc.sql(ACTIVE_REPORT_FAVORITES + " AND report_id = :report")
        .param("member", memberId).param("report", reportId).query(FavoriteRepository::entry).optional();
  }

  public Optional<Entry> find(long memberId, long favoriteId) {
    return jdbc.sql(ACTIVE_REPORT_FAVORITES + " AND id = :favorite")
        .param("member", memberId).param("favorite", favoriteId).query(FavoriteRepository::entry).optional();
  }

  public List<Entry> list(long memberId, Status status) {
    return jdbc.sql(ACTIVE_REPORT_FAVORITES + " AND status = :status ORDER BY created_at DESC, id DESC")
        .param("member", memberId).param("status", status.name()).query(FavoriteRepository::entry).list();
  }

  public long insert(long memberId, ReportDetail report, Status status, OffsetDateTime now) {
    var profit = report.internalDiagnosis().profitability();
    var summary = report.summary();
    var product = report.product();
    var option = product.selectedOption();
    boolean manual = report.source() == AnalysisSource.MANUAL;
    var stability = report.internalDiagnosis().supplyStability();
    var stock = option != null ? option.stockQuantity() : stability == null ? null : stability.stockQuantity();
    long id = jdbc.sql("""
        INSERT INTO chozy.member_favorites (
          member_id, report_id, product_name, keyword, status, wholesale_price, shipping_fee, expected_selling_price,
          profit_per_unit, margin_rate, saved_score, saved_supply_score, saved_market_score,
          created_at, updated_at, status_updated_at, tracking_source, source_product_id, product_image_url,
          purchase_url, supplier_name, option_id, option_name, current_price, current_stock, search_volume,
          fee_rate, market_price, next_supply_at, next_market_at, market_price_at
        ) VALUES (
          :member, :report, :name, :keyword, :status, :price, :shipping, :selling,
          :profit, :margin, :score, :supply, :market, :now, :now, :now, :source, :product, :image,
          :url, :seller, :option, :label, :price, :stock, :volume, :fee, :marketPrice, :nextSupply, :nextMarket, :marketPriceAt
        ) RETURNING id
        """).param("member", memberId).param("report", report.reportId()).param("name", report.product().productName())
        .param("keyword", report.externalDiagnosis().keyword()).param("status", status.name())
        .param("price", profit.wholesalePrice()).param("shipping", profit.shippingFee())
        .param("selling", profit.expectedSellingPrice()).param("profit", profit.profitPerUnit())
        .param("margin", profit.marginRate()).param("score", summary.score())
        .param("supply", summary.supplyConditionScore()).param("market", summary.marketConditionScore())
        .param("source", report.source().name()).param("product", product.productId())
        .param("image", product.productImageUrl()).param("url", product.purchaseUrl())
        .param("seller", product.supplierName()).param("option", option == null ? null : option.optionId())
        .param("label", option == null ? null : option.optionName()).param("stock", stock)
        .param("volume", report.externalDiagnosis().monthlySearchCount()).param("fee", profit.feeRate())
        .param("marketPrice", profit.marketPrice()).param("nextSupply", manual ? null : now)
        .param("marketPriceAt", profit.marketPrice() == null ? null : report.analyzedAt())
        .param("nextMarket", now.plusDays(7)).param("now", now).query(Long.class).single();
    if (!manual) observe(id, now, profit.wholesalePrice(), stock);
    return id;
  }

  public void observe(long id, OffsetDateTime at, BigDecimal price, BigDecimal stock) {
    jdbc.sql("""
        INSERT INTO chozy.favorite_observations (favorite_id, observed_at, price, stock)
        VALUES (:id, :at, :price, :stock)
        """).param("id", id).param("at", at).param("price", price).param("stock", stock).update();
  }

  public List<Observation> history(long id, OffsetDateTime start) {
    return jdbc.sql("""
        SELECT observed_at, price, stock FROM chozy.favorite_observations
        WHERE favorite_id=:id AND observed_at >= :start ORDER BY observed_at
        """).param("id", id).param("start", start).query((row, i) -> new Observation(
            time(row, "observed_at"), row.getBigDecimal("price"), row.getBigDecimal("stock"))).list();
  }

  public record Observation(OffsetDateTime at, BigDecimal price, BigDecimal stock) {}

  public void changeStatus(long memberId, long favoriteId, Status status, OffsetDateTime now) {
    jdbc.sql("""
        UPDATE chozy.member_favorites SET status = :status, status_updated_at = :now
        WHERE member_id = :member AND id = :favorite AND deleted_at IS NULL
        """).param("member", memberId).param("favorite", favoriteId).param("status", status.name())
        .param("now", now).update();
  }

  public boolean delete(long memberId, long favoriteId, OffsetDateTime now) {
    return jdbc.sql("""
        UPDATE chozy.member_favorites SET deleted_at = :now
        WHERE member_id = :member AND id = :favorite AND deleted_at IS NULL
        """).param("member", memberId).param("favorite", favoriteId).param("now", now).update() == 1;
  }

  public long recordSale(Entry favorite, SaleResult result, OffsetDateTime now) {
    return jdbc.sql("""
        INSERT INTO chozy.favorite_sales_results (favorite_id, result, score, supply_score, market_score, recorded_at)
        VALUES (:favorite, :result, :score, :supply, :market, :now) RETURNING id
        """).param("favorite", favorite.id()).param("result", result.name()).param("score", favorite.score())
        .param("supply", favorite.supplyScore()).param("market", favorite.marketScore()).param("now", now)
        .query(Long.class).single();
  }

  public Optional<LatestSale> latestSale(long favoriteId) {
    return jdbc.sql("""
        SELECT result, recorded_at FROM chozy.favorite_sales_results WHERE favorite_id = :favorite
        ORDER BY recorded_at DESC, id DESC LIMIT 1
        """).param("favorite", favoriteId)
        .query((row, index) -> new LatestSale(SaleResult.valueOf(row.getString("result")), time(row, "recorded_at")))
        .optional();
  }

  private static Entry entry(ResultSet row, int index) throws SQLException {
    return new Entry(row.getLong("id"), row.getLong("report_id"), row.getString("product_name"),
        Status.valueOf(row.getString("status")), row.getBigDecimal("wholesale_price"),
        row.getBigDecimal("shipping_fee"), row.getBigDecimal("expected_selling_price"),
        row.getBigDecimal("profit_per_unit"), row.getBigDecimal("margin_rate"), score(row, "score"),
        score(row, "supply_score"), score(row, "market_score"),
        time(row, "created_at"), time(row, "updated_at"), time(row, "status_updated_at"),
        AnalysisSource.valueOf(row.getString("tracking_source")), row.getString("source_product_id"),
        row.getString("product_image_url"), row.getString("purchase_url"), row.getString("supplier_name"),
        row.getString("option_id") == null ? null : new SelectedOption(row.getString("option_id"), row.getString("option_name")),
        row.getBigDecimal("current_price"), row.getBigDecimal("current_stock"), row.getBigDecimal("saved_score"),
        row.getBigDecimal("saved_supply_score"), row.getBigDecimal("saved_market_score"),
        time(row, "supply_at"), time(row, "market_at"), time(row, "market_price_at"));
  }

  private static BigDecimal score(ResultSet row, String name) throws SQLException {
    boolean refreshed = row.getObject("supply_at") != null || row.getObject("market_at") != null
        || row.getBigDecimal("current_score") != null;
    return row.getBigDecimal((refreshed ? "current_" : "saved_") + name);
  }

  private static OffsetDateTime time(ResultSet row, String column) throws SQLException {
    var at = row.getObject(column, OffsetDateTime.class);
    return at == null ? null : at.atZoneSameInstant(KOREA).toOffsetDateTime();
  }

  public record Entry(long id, long reportId, String productName, Status status, BigDecimal wholesalePrice,
      BigDecimal shippingFee, BigDecimal expectedSellingPrice, BigDecimal profitPerUnit, BigDecimal marginRate,
      BigDecimal score, BigDecimal supplyScore, BigDecimal marketScore, OffsetDateTime createdAt,
      OffsetDateTime updatedAt, OffsetDateTime statusUpdatedAt, AnalysisSource source, String productId,
      String image, String url, String seller, SelectedOption option, BigDecimal currentPrice, BigDecimal stock,
      BigDecimal savedScore, BigDecimal savedSupply, BigDecimal savedMarket, OffsetDateTime supplyAt,
      OffsetDateTime marketAt, OffsetDateTime marketPriceAt) {
    public BigDecimal price() {
      return currentPrice == null ? wholesalePrice : currentPrice;
    }
  }
}
