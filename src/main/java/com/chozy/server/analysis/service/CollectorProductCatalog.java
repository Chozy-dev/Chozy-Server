package com.chozy.server.analysis.service;

import com.chozy.server.analysis.dto.AnalysisSource;
import com.chozy.server.analysis.dto.UrlAnalyses.Option;
import com.chozy.server.common.error.BusinessException;
import com.chozy.server.common.error.ErrorCode;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

final class CollectorProductCatalog implements UrlProductCatalog {
  // A missing Collector row is not evidence that a supplier product does not exist.
  private static final String LOOKUP = """
      SELECT p.product_name, p.image_url, p.seller_nickname, p.options_complete, p.sellable,
             p.shipping_fee, p.shipping_payment, p.current_supply_price, p.supply_price_status,
             p.status AS product_status, p.stock_quantity AS product_stock, o.id AS option_row, o.source_option_id, o.option_name,
             o.price, o.price_meaning, o.price_confidence, o.stock_quantity, o.status,
             o.last_observed_at = p.current_observed_at AS same_observation
        FROM public.products p
        LEFT JOIN public.product_options o ON o.product_id=p.id AND o.membership_status='present'
       WHERE p.platform=? AND p.external_product_id=?
         AND p.current_observed_at BETWEEN now() - interval '24 hours' AND now()
       ORDER BY o.id
      """;
  private final JdbcTemplate jdbc;

  CollectorProductCatalog(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<Product> find(AnalysisSource source, String productId) {
    return lookup(source, productId, false);
  }

  @Override
  public Optional<Product> tracking(AnalysisSource source, String productId) {
    return lookup(source, productId, true);
  }

  private Optional<Product> lookup(AnalysisSource source, String productId, boolean tracking) {
    var platform = switch (source) {
      case DOMEME -> "domeggook";
      case OWNERCLAN -> "ownerclan";
      default -> throw unavailable();
    };
    try {
      return jdbc.query(LOOKUP, rows -> { return read(rows, tracking); }, platform, productId);
    } catch (DataAccessException ex) {
      throw unavailable();
    }
  }

  static Optional<Product> read(ResultSet rows) throws SQLException {
    return read(rows, false);
  }

  private static Optional<Product> read(ResultSet rows, boolean tracking) throws SQLException {
    if (!rows.next() || !rows.getBoolean("options_complete")) throw unavailable();
    String productStatus = rows.getString("product_status");
    boolean soldOut = "soldout".equals(productStatus) || "품절".equals(productStatus);
    if (!rows.getBoolean("sellable") && !(tracking && soldOut)) throw unavailable();
    var name = rows.getString("product_name");
    var shipping = rows.getBigDecimal("shipping_fee");
    if (name == null || name.isBlank() || name.length() > 500 || shipping == null || shipping.signum() < 0) {
      throw unavailable();
    }
    var image = rows.getString("image_url");
    var seller = rows.getString("seller_nickname");
    var payment = rows.getString("shipping_payment");
    var stock = soldOut ? BigDecimal.ZERO : rows.getBigDecimal("product_stock");
    var base = rows.getBigDecimal("current_supply_price");
    var options = new ArrayList<Option>();
    if (rows.getObject("option_row") == null) {
      if (!"source_contract".equals(rows.getString("supply_price_status")) || base == null || base.signum() <= 0
          || !tracking && stock != null && stock.signum() <= 0) throw unavailable();
    } else {
      var ids = new HashSet<String>();
      do {
        if (!rows.getBoolean("same_observation")) throw unavailable();
        var status = rows.getString("status");
        if ("hidden".equals(status) || "discontinued".equals(status) || "unavailable".equals(status)
            || !tracking && "soldout".equals(status)) continue;
        var id = rows.getString("source_option_id");
        var price = rows.getBigDecimal("price");
        var label = rows.getString("option_name");
        var quantity = soldOut || "soldout".equals(status) ? BigDecimal.ZERO : rows.getBigDecimal("stock_quantity");
        if (!"available".equals(status) && !"soldout".equals(status)
            || id == null || id.isBlank() || id.length() > 200 || !ids.add(id)
            || price == null || price.signum() <= 0 || !"final".equals(rows.getString("price_meaning"))
            || !"source_contract".equals(rows.getString("price_confidence"))) throw unavailable();
        if (!tracking && quantity != null && quantity.signum() <= 0) continue;
        options.add(new Option(id, label == null || label.isBlank() ? id : label, price, quantity));
      } while (rows.next());
      if (options.isEmpty()) throw unavailable();
      base = options.getFirst().price();
      for (var option : options) {
        if (option.price().compareTo(base) != 0) {
          base = null;
          break;
        }
      }
    }
    return Optional.of(new Product(name, options, base, shipping, payment, image, seller, stock));
  }

  private static BusinessException unavailable() {
    return new BusinessException(ErrorCode.URL_ANALYSIS_UNAVAILABLE);
  }
}
