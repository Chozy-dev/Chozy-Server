package com.chozy.server.favorite.service;

import com.chozy.server.analysis.dto.AnalysisSource;
import com.chozy.server.analysis.dto.ManualAnalysisInput;
import com.chozy.server.analysis.service.TrackedMarket;
import com.chozy.server.analysis.service.UrlProductCatalog;
import com.chozy.server.favorite.repository.FavoriteRepository;
import com.chozy.server.favorite.service.FavoriteAlerts.Values;
import com.chozy.server.notification.service.NotificationService;
import com.chozy.server.report.service.ReportRecalculator;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Profile({"database", "dbdev"})
@ConditionalOnProperty(name = "app.favorites.tracking", havingValue = "true")
class FavoriteTracker {
  private static final Logger LOG = LoggerFactory.getLogger(FavoriteTracker.class);
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final FavoriteRepository favorites;
  private final NotificationService notifications;
  private final UrlProductCatalog catalog;
  private final TrackedMarket market;
  private final boolean email;
  private final Clock clock;

  FavoriteTracker(JdbcClient jdbc, TransactionTemplate transactions, FavoriteRepository favorites,
      NotificationService notifications, ObjectProvider<UrlProductCatalog> catalog, ObjectProvider<TrackedMarket> market,
      @Value("${app.favorites.email:false}") boolean email,
      @Value("${app.favorites.market-refresh:false}") boolean refresh, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.favorites = favorites;
    this.notifications = notifications;
    this.catalog = catalog.getIfAvailable();
    this.market = refresh ? market.getObject() : null;
    if (this.catalog == null && this.market == null) throw new IllegalStateException("Missing tracking sources");
    this.email = email;
    this.clock = clock;
  }

  // Lease one item atomically. Never hold a transaction open during Collector or market requests.
  @Scheduled(fixedDelayString = "${app.favorites.poll-ms:10000}", scheduler = "favoriteScheduler")
  void poll() {
    var job = jdbc.sql("""
        WITH due AS (
          SELECT f.id,
            coalesce(:supply AND next_supply_at <= now(),false) AS supply_due,
            coalesce(:market AND next_market_at <= now(),false) AS market_due
          FROM chozy.member_favorites f JOIN chozy.members m ON m.id=f.member_id
          WHERE f.deleted_at IS NULL AND m.withdrawn_at IS NULL AND f.report_id IS NOT NULL
            AND (f.tracking_lease IS NULL OR f.tracking_lease <= now())
            AND ((:supply AND next_supply_at <= now()) OR (:market AND next_market_at <= now()))
          ORDER BY least(next_supply_at,next_market_at), f.id LIMIT 1 FOR UPDATE OF f SKIP LOCKED
        )
        UPDATE chozy.member_favorites f SET tracking_lease=now() + interval '15 minutes'
        FROM due WHERE f.id=due.id
        RETURNING f.id, f.member_id, f.tracking_lease, f.keyword, f.market_price, f.fee_rate, f.search_volume,
                  due.supply_due, due.market_due
        """).param("supply", catalog != null).param("market", market != null)
        .query((r, i) -> new Job(r.getLong("id"), r.getLong("member_id"),
            r.getObject("tracking_lease", OffsetDateTime.class), r.getString("keyword"),
            r.getBigDecimal("market_price"), r.getBigDecimal("fee_rate"), r.getBigDecimal("search_volume"),
            r.getBoolean("supply_due"), r.getBoolean("market_due"))).optional();
    job.ifPresent(this::refresh);
  }

  boolean refreshPrice(long member, long id) {
    if (market == null) return false;
    var claimed = jdbc.sql("""
        UPDATE chozy.member_favorites SET tracking_lease=now()+interval '15 minutes'
        WHERE id=:id AND member_id=:member AND deleted_at IS NULL
          AND (tracking_lease IS NULL OR tracking_lease<=now())
          AND coalesce(market_price_at,created_at) < now()-interval '24 hours'
        RETURNING tracking_lease, keyword, market_price, fee_rate, search_volume
        """).param("id", id).param("member", member)
        .query((r, i) -> new Job(id, member, r.getObject("tracking_lease", OffsetDateTime.class),
            r.getString("keyword"), r.getBigDecimal("market_price"), r.getBigDecimal("fee_rate"),
            r.getBigDecimal("search_volume"), false, false)).optional();
    if (claimed.isEmpty()) return false;
    var job = claimed.get();
    var entry = favorites.find(member, id).orElse(null);
    if (entry == null) return false;
    var name = marketName(entry);
    BigDecimal price;
    try {
      price = market.price(name, entry.shippingFee());
    } catch (RuntimeException ex) {
      return false;
    }
    if (price == null) return false;
    var selling = entry.expectedSellingPrice() == null ? price : entry.expectedSellingPrice();
    var totals = ReportRecalculator.track(entry.price(), entry.shippingFee(), job.fee(), selling, entry.marketScore());
    var before = new Values(entry.price(), entry.stock(), entry.score(), job.volume());
    var next = new Update(new Values(entry.price(), entry.stock(), totals.score(), job.volume()),
        entry.shippingFee(), entry.marketScore(), price, totals, false, false);
    return Boolean.TRUE.equals(transactions.execute(status -> save(job, entry.productName(), before, next)));
  }

  private static String marketName(FavoriteRepository.Entry entry) {
    var name = entry.productName();
    return entry.option() == null || entry.option().optionName() == null || name.contains(entry.option().optionName())
        ? name : name + " " + entry.option().optionName();
  }

  private void refresh(Job job) {
    var entry = favorites.find(job.member(), job.id()).orElse(null);
    if (entry == null) return;
    var before = new Values(entry.price(), entry.stock(), entry.score(), job.volume());
    BigDecimal price = entry.price(), stock = entry.stock(), shipping = entry.shippingFee();
    BigDecimal marketPrice = job.marketPrice(), marketScore = entry.marketScore(), volume = job.volume();
    boolean supplied = false, analyzed = false;
    if (job.supply() && entry.source() != AnalysisSource.MANUAL) {
      try {
        var product = catalog.tracking(entry.source(), entry.productId()).orElseThrow();
        if (entry.option() != null) {
          var option = product.options().stream().filter(o -> o.optionId().equals(entry.option().optionId()))
              .findFirst().orElseThrow();
          price = option.price();
          if (option.stockQuantity() != null) stock = option.stockQuantity();
        } else {
          if (product.basePrice() == null) throw new IllegalStateException("Option required");
          price = product.basePrice();
          if (product.stock() != null) stock = product.stock();
        }
        shipping = product.shippingFee();
        supplied = true;
      } catch (RuntimeException ex) {
        LOG.warn("Supply update deferred for favorite {} ({})", job.id(), ex.getClass().getSimpleName());
      }
    }
    if (job.market()) {
      try {
        var name = marketName(entry);
        var result = market.track(new ManualAnalysisInput(name, price, shipping, false, null, job.keyword()));
        var data = result.snapshot();
        if (result.dataLabQuotaExhausted() || !data.at("/externalDiagnosis/monthlySearchCount").isNumber()
            || !data.at("/summary/marketConditionScore").isNumber()
            || !data.at("/internalDiagnosis/profitability/marketPrice").isNumber()) {
          throw new IllegalStateException("Incomplete market data");
        }
        volume = data.at("/externalDiagnosis/monthlySearchCount").decimalValue();
        marketScore = data.at("/summary/marketConditionScore").decimalValue();
        marketPrice = data.at("/internalDiagnosis/profitability/marketPrice").decimalValue();
        analyzed = true;
      } catch (RuntimeException ex) {
        LOG.warn("Market update deferred for favorite {} ({})", job.id(), ex.getClass().getSimpleName());
      }
    }
    if (!analyzed && !supplied) return;
    var selling = entry.expectedSellingPrice() == null ? marketPrice : entry.expectedSellingPrice();
    var totals = ReportRecalculator.track(price, shipping, job.fee(), selling, marketScore);
    var next = new Update(new Values(price, stock, totals.score(), volume), shipping, marketScore,
        marketPrice, totals, supplied, analyzed);
    transactions.executeWithoutResult(status -> save(job, entry.productName(), before, next));
  }

  private boolean save(Job job, String name, Values before, Update next) {
    var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    var after = next.values();
    int changed = jdbc.sql("""
        UPDATE chozy.member_favorites f SET current_price=:price, current_stock=:stock, shipping_fee=:shipping,
          current_score=:score, current_supply_score=:supplyScore, current_market_score=:marketScore,
          market_price=:marketPrice, search_volume=:volume, updated_at=:at, profit_per_unit=:profit, margin_rate=:margin,
          supply_at=CASE WHEN :supplied THEN :at ELSE supply_at END,
          market_at=CASE WHEN :analyzed THEN :at ELSE market_at END,
          market_price_at=CASE WHEN :analyzed OR NOT :supplied THEN :at ELSE market_price_at END,
          next_supply_at=CASE WHEN :supplied THEN now()+interval '24 hours'
            WHEN :supplyDue THEN now()+interval '15 minutes' ELSE next_supply_at END,
          next_market_at=CASE WHEN :analyzed THEN now()+interval '7 days'
            WHEN :marketDue THEN now()+interval '15 minutes' ELSE next_market_at END,
          tracking_lease=NULL
        WHERE f.id=:id AND f.deleted_at IS NULL AND f.tracking_lease=:lease AND f.tracking_lease>now()
          AND EXISTS (SELECT 1 FROM chozy.members WHERE id=f.member_id AND withdrawn_at IS NULL)
        """).param("price", after.price()).param("stock", after.stock()).param("shipping", next.shipping())
        .param("score", after.score()).param("supplyScore", next.totals().supplyScore())
        .param("marketScore", next.marketScore()).param("marketPrice", next.marketPrice())
        .param("volume", after.volume()).param("at", at).param("profit", next.totals().profit())
        .param("margin", next.totals().margin()).param("supplied", next.supplied()).param("analyzed", next.analyzed())
        .param("supplyDue", job.supply()).param("marketDue", job.market())
        .param("id", job.id()).param("lease", job.lease()).update();
    if (changed != 1) return false;
    if (next.supplied()) favorites.observe(job.id(), at, after.price(), after.stock());
    var settings = notifications.currentSettings(job.member());
    for (var alert : FavoriteAlerts.changes(before, after, settings)) {
      jdbc.sql("""
          INSERT INTO chozy.member_notifications(member_id,type,title,message,favorite_id,created_at,email_due_at)
          VALUES (:member,:type,:title,:message,:favorite,:at,:due)
          """).param("member", job.member()).param("type", alert.type().name()).param("title", alert.title())
          .param("message", name + " · " + alert.title()).param("favorite", job.id()).param("at", at)
          .param("due", email && settings.emailEnabled() ? at : null).update();
    }
    return true;
  }

  private record Job(long id, long member, OffsetDateTime lease, String keyword, BigDecimal marketPrice,
      BigDecimal fee, BigDecimal volume, boolean supply, boolean market) {}
  private record Update(Values values, BigDecimal shipping, BigDecimal marketScore, BigDecimal marketPrice,
      ReportRecalculator.TrackedValues totals, boolean supplied, boolean analyzed) {}
}
