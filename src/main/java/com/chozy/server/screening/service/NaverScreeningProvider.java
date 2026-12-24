package com.chozy.server.screening.service;

import com.chozy.server.common.error.BusinessException;
import com.chozy.server.common.error.ErrorCode;
import com.chozy.server.integration.external.MarketApiClient;
import com.chozy.server.screening.dto.Screenings.CompetitionLevel;
import com.chozy.server.screening.dto.Screenings.Daily;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile({"database", "dbdev"})
@ConditionalOnProperty(name = {"app.analysis.market.enabled", "app.screening.enabled"}, havingValue = "true")
final class NaverScreeningProvider implements ScreeningDataProvider {
  private final MarketApiClient client;

  NaverScreeningProvider(MarketApiClient client) {
    this.client = client;
  }

  @Override
  public SearchBatch search(List<String> keywords, LocalDate end) {
    try {
      var result = new HashMap<String, SearchData>();
      boolean limited = false;
      for (int i = 0; i < keywords.size(); i += 5) {
        var group = keywords.subList(i, Math.min(i + 5, keywords.size()));
        var hints = group.stream().map(NaverScreeningProvider::normalize).distinct().toList();
        var ads = new HashMap<String, AdMetrics>();
        for (var row : client.keywordBatch(hints)) {
          var key = normalize(row.path("relKeyword").asText(""));
          if (hints.contains(key)) ads.put(key, metrics(row));
        }
        if (!ads.keySet().containsAll(hints)) throw new IllegalStateException("Missing exact keyword");
        var trends = new HashMap<String, List<Daily>>();
        if (!limited) {
          try {
            for (var item : client.screeningTrends(group, end)) {
              var title = item.path("title").asText("");
              if (!group.contains(title) || trends.put(title, daily(item.path("data"), end)) != null) {
                throw new IllegalStateException("Unexpected trend group");
              }
            }
          } catch (MarketApiClient.ScreeningTrendLimit | MarketApiClient.DataLabDailyLimit exhausted) {
            limited = true;
          }
        }
        for (var keyword : group) {
          result.put(keyword, new SearchData(ads.get(normalize(keyword)), trends.getOrDefault(keyword, List.of())));
        }
      }
      return new SearchBatch(result, limited ? "오늘의 검색 추세 조회 한도에 도달해 일부 추세를 제외했어요." : null);
    } catch (RuntimeException ex) {
      throw new BusinessException(ErrorCode.SCREENING_UNAVAILABLE);
    }
  }

  @Override
  public List<Daily> shopping(String keyword, String categoryCode, LocalDate end) {
    try {
      return daily(client.shopping(keyword, categoryCode, end), end);
    } catch (RuntimeException ex) {
      throw new BusinessException(ErrorCode.SCREENING_UNAVAILABLE);
    }
  }

  private static String normalize(String keyword) {
    return keyword.replaceAll("(?U)[\\s,]+", "").toUpperCase(Locale.ROOT);
  }

  private static AdMetrics metrics(JsonNode row) {
    var pc = row.path("monthlyPcQcCnt").asText().strip().replace("< ", "<");
    var mobile = row.path("monthlyMobileQcCnt").asText().strip().replace("< ", "<");
    var competition = switch (row.path("compIdx").asText()) {
      case "낮음" -> CompetitionLevel.LOW;
      case "중간" -> CompetitionLevel.MEDIUM;
      case "높음" -> CompetitionLevel.HIGH;
      default -> throw new IllegalStateException("Invalid competition");
    };
    long desktop = count(pc);
    long phone = count(mobile);
    Math.addExact(desktop, phone);
    return new AdMetrics(desktop, phone, pc.equals("<10") || mobile.equals("<10"),
        number(row.path("monthlyAvePcCtr")),
        number(row.path("monthlyAveMobileCtr")), competition, number(row.path("plAvgDepth")));
  }

  private static long count(String value) {
    if (value.equals("<10")) return 5;
    if (!value.matches("[0-9]+")) throw new IllegalStateException("Invalid volume");
    return Long.parseLong(value);
  }

  private static BigDecimal number(JsonNode node) {
    var text = node.asText().strip();
    if (!text.matches("[0-9]{1,16}(?:\\.[0-9]{1,16})?") && !node.isNumber()) {
      throw new IllegalStateException("Invalid metric");
    }
    var value = node.isNumber() ? node.decimalValue() : new BigDecimal(text);
    if (value.signum() < 0) throw new IllegalStateException("Negative metric");
    return value;
  }

  private static List<Daily> daily(JsonNode rows, LocalDate end) {
    if (!rows.isArray()) throw new IllegalStateException("Missing daily data");
    var dates = new TreeMap<LocalDate, Daily>();
    for (var row : rows) {
      var date = LocalDate.parse(row.path("period").asText());
      var ratio = number(row.path("ratio"));
      if (date.isAfter(end) || date.isBefore(end.minusYears(1).minusDays(27))
          || ratio.compareTo(BigDecimal.valueOf(100)) > 0 || dates.put(date, new Daily(date, ratio)) != null) {
        throw new IllegalStateException("Invalid daily data");
      }
    }
    return List.copyOf(dates.values());
  }
}
