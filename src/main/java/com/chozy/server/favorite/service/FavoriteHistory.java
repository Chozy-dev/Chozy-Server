package com.chozy.server.favorite.service;

import com.chozy.server.favorite.dto.Favorites.*;
import com.chozy.server.favorite.repository.FavoriteRepository.Observation;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

record FavoriteHistory(PriceHistory prices, StockHistory stock) {
  static FavoriteHistory build(List<Observation> rows, LocalDate today, int days) {
    var prices = new TreeMap<LocalDate, PricePoint>();
    var periods = new ArrayList<StockPeriod>();
    LocalDate start = null;
    for (var row : rows) {
      var day = row.at().toLocalDate();
      if (!day.isBefore(today.minusDays(days - 1L))) prices.put(day, new PricePoint(day, row.price()));
      if (row.stock() == null) continue;
      if (row.stock().signum() == 0) {
        if (start == null) start = day;
      } else if (start != null) {
        periods.add(new StockPeriod(start, day, ChronoUnit.DAYS.between(start, day)));
        start = null;
      }
    }
    if (start != null) periods.add(new StockPeriod(start, null, ChronoUnit.DAYS.between(start, today) + 1));
    return new FavoriteHistory(new PriceHistory(days, List.copyOf(prices.values())),
        new StockHistory(90, periods.size(), periods.stream().mapToLong(StockPeriod::durationDays).sum(),
            start != null, List.copyOf(periods)));
  }
}
