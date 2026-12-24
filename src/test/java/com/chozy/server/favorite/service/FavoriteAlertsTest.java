package com.chozy.server.favorite.service;

import static java.math.BigDecimal.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chozy.server.favorite.repository.FavoriteRepository.Observation;
import com.chozy.server.favorite.service.FavoriteAlerts.Values;
import com.chozy.server.notification.dto.NotificationSettings;
import com.chozy.server.notification.dto.NotificationSettings.*;
import com.chozy.server.notification.dto.Notifications.Type;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class FavoriteAlertsTest {
  @Test
  void checksThresholdsAndNeverInfersOutageFromMissingData() {
    var settings = new NotificationSettings(true, false, PushStatus.COMING_SOON,
        new EventTypes(true, true, true, true, true), new Thresholds(10, 5, 30), null);
    var before = new Values(valueOf(100), ONE, valueOf(70), valueOf(100));
    var after = new Values(valueOf(90), ZERO, valueOf(75), valueOf(130));
    assertThat(FavoriteAlerts.changes(before, after, settings)).extracting(FavoriteAlerts.Alert::type)
        .containsExactlyInAnyOrder(Type.SCORE_CHANGE, Type.STOCK_OUT, Type.SEARCH_VOLUME, Type.SUPPLY_PRICE);
    assertThat(FavoriteAlerts.changes(after, before, settings)).extracting(FavoriteAlerts.Alert::type)
        .contains(Type.STOCK_RESTOCK).doesNotContain(Type.SEARCH_VOLUME);
    assertThat(FavoriteAlerts.changes(before, new Values(valueOf(91), null, null, null), settings)).isEmpty();
    assertThat(FavoriteAlerts.changes(after, after, settings)).isEmpty();
    var off = new NotificationSettings(true, true, PushStatus.COMING_SOON,
        new EventTypes(false, false, false, false, false), settings.thresholds(), null);
    assertThat(FavoriteAlerts.changes(before, after, off)).isEmpty();
  }

  @Test
  void usesLastPricePerDayAndSeparatesRestockedAndOpenPeriods() {
    var at = OffsetDateTime.parse("2026-12-01T03:00:00+09:00");
    var history = FavoriteHistory.build(List.of(new Observation(at, TEN, ZERO),
        new Observation(at.plusDays(2), TEN, ONE), new Observation(at.plusDays(7), ONE, ONE),
        new Observation(at.plusDays(7).plusHours(1), TEN, ZERO)), at.plusDays(8).toLocalDate(), 7);
    assertThat(history.stock().count()).isEqualTo(2);
    assertThat(history.stock().totalDays()).isEqualTo(4);
    assertThat(history.stock().isCurrentlyOutOfStock()).isTrue();
    assertThat(history.prices().items()).hasSize(2);
    assertThat(history.prices().items().getLast().price()).isEqualTo(TEN);
  }
}
