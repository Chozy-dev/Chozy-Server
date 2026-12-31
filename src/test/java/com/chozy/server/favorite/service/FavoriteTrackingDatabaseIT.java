package com.chozy.server.favorite.service;

import static java.math.BigDecimal.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.chozy.server.analysis.dto.UrlAnalyses.Option;
import com.chozy.server.analysis.service.UrlProductCatalog;
import com.chozy.server.favorite.repository.FavoriteRepository;
import com.chozy.server.notification.service.NotificationService;
import com.chozy.server.support.AccountPostgresITSupport;
import com.chozy.server.analysis.service.ManualAnalysisWorker;
import com.chozy.server.analysis.service.TrackingMarketFixture;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.MediaType;

@Import(TrackingMarketFixture.class)
@TestPropertySource(properties = "app.analysis.worker-cron=-")
class FavoriteTrackingDatabaseIT extends AccountPostgresITSupport {
  @Autowired ManualAnalysisWorker analyses;
  @Autowired FavoriteRepository favorites;
  @Autowired NotificationService notifications;

  @Test
  void tracksOnlySavedOptionAndStopsOnDelete() throws Exception {
    var owner = account();
    String payload = """
        {"url":"https://www.ownerclan.com/V2/product/view.php?selfcode=P1","keyword":"물병","selectedOptionId":"01"}
        """;
    long job = response(mvc.perform(post("/search/analyses/url").header("Authorization", owner.bearer())
        .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isAccepted()))
        .at("/data/analysisId").asLong();
    analyses.runNext();
    long report = response(mvc.perform(get("/search/analyses/{id}/status", job).header("Authorization", owner.bearer()))
        .andExpect(jsonPath("$.data.analysisStatus").value("COMPLETED"))).at("/data/reportId").asLong();
    mvc.perform(get("/search/reports/{id}", report).header("Authorization", owner.bearer()))
        .andExpect(jsonPath("$.data.product.selectedOption.price").value(1000));
    var response = mvc.perform(post("/favorites").header("Authorization", owner.bearer())
        .contentType(MediaType.APPLICATION_JSON).content("{\"reportId\":" + report + ",\"status\":\"INTERESTED\"}"))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.data.selectedOption.optionId").value("01"));
    long id = response(response).at("/data/favoriteId").asLong();
    // Registration uses the JVM clock, but the poll query compares against PostgreSQL now().
    assertThat(jdbc.sql("""
        UPDATE chozy.member_favorites SET next_supply_at=now()
        WHERE id=:id AND next_supply_at=created_at
        """).param("id", id).update()).isOne();
    var beans = new DefaultListableBeanFactory();
    beans.registerSingleton("catalog", (UrlProductCatalog) (source, key) -> Optional.of(new UrlProductCatalog.Product(
        "물병", List.of(new Option("02", "파랑", ONE, TEN), new Option("01", "빨강", valueOf(1200), ZERO)),
        null, ZERO, "FREE", null, null, null)));
    var worker = new FavoriteTracker(jdbc, transactions, favorites, notifications,
        beans.getBeanProvider(UrlProductCatalog.class),
        beans.getBeanProvider(com.chozy.server.analysis.service.TrackedMarket.class), true, false, clock);
    worker.poll();
    worker.poll();
    mvc.perform(get("/favorites/" + id).header("Authorization", owner.bearer())).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.product.wholesalePrice").value(1200))
        .andExpect(jsonPath("$.data.stockoutHistory.isCurrentlyOutOfStock").value(true));
    assertThat(jdbc.sql("""
        SELECT type FROM chozy.member_notifications WHERE favorite_id=:id AND email_due_at IS NOT NULL
        """).param("id", id).query(String.class).list()).containsExactlyInAnyOrder("SUPPLY_PRICE", "STOCK_OUT");
    mvc.perform(get("/home/notifications").header("Authorization", owner.bearer()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(2));
    mvc.perform(delete("/favorites/" + id).header("Authorization", owner.bearer())).andExpect(status().isOk());
    jdbc.sql("UPDATE chozy.member_favorites SET next_supply_at=now() WHERE id=:id").param("id", id).update();
    worker.poll();
    assertThat(jdbc.sql("SELECT count(*) FROM chozy.favorite_observations WHERE favorite_id=:id")
        .param("id", id).query(Integer.class).single()).isEqualTo(2);
  }
}
