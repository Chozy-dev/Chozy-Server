package com.chozy.server.favorite.service;

import com.chozy.server.notification.dto.NotificationSettings;
import com.chozy.server.notification.dto.Notifications.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

final class FavoriteAlerts {
  record Values(BigDecimal price, BigDecimal stock, BigDecimal score, BigDecimal volume) {}
  record Alert(Type type, String title) {}

  static List<Alert> changes(Values before, Values after, NotificationSettings settings) {
    var enabled = settings.eventTypes();
    var limits = settings.thresholds();
    var alerts = new ArrayList<Alert>();
    if (enabled.supplyPriceEnabled() && changed(before.price(), after.price(), limits.supplyPriceChangePercent())) {
      alerts.add(new Alert(Type.SUPPLY_PRICE, "공급가가 변동됐어요"));
    }
    if (enabled.scoreChangeEnabled() && before.score() != null && after.score() != null
        && before.score().subtract(after.score()).abs().compareTo(BigDecimal.valueOf(limits.scoreChangePoints())) >= 0) {
      alerts.add(new Alert(Type.SCORE_CHANGE, "종합점수가 변동됐어요"));
    }
    if (before.stock() != null && after.stock() != null) {
      if (enabled.stockOutEnabled() && before.stock().signum() > 0 && after.stock().signum() == 0)
        alerts.add(new Alert(Type.STOCK_OUT, "관심상품이 품절됐어요"));
      if (enabled.restockEnabled() && before.stock().signum() == 0 && after.stock().signum() > 0)
        alerts.add(new Alert(Type.STOCK_RESTOCK, "관심상품이 재입고됐어요"));
    }
    if (enabled.searchVolumeEnabled() && changed(before.volume(), after.volume(), limits.searchVolumeIncreasePercent())
        && after.volume().compareTo(before.volume()) > 0) {
      alerts.add(new Alert(Type.SEARCH_VOLUME, "검색량이 급상승했어요"));
    }
    return alerts;
  }

  private static boolean changed(BigDecimal previous, BigDecimal current, int percent) {
    return previous != null && previous.signum() > 0 && current != null
        && current.subtract(previous).abs().movePointRight(2).compareTo(previous.multiply(BigDecimal.valueOf(percent))) >= 0;
  }
}
