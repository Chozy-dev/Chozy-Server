package com.chozy.server.integration.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public final class MarketApiClient {
  private static final String COUPANG_SEARCH = "/v2/providers/affiliate_open_api/apis/openapi/products/search";
  private static final String SEARCH_AD = "/keywordstool";
  private static final DateTimeFormatter COUPANG_DATE =
      DateTimeFormatter.ofPattern("yyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
  private static final Duration CACHE_TTL = Duration.ofMinutes(10);
  private static final int CACHE_LIMIT = 256;

  private final RestClient http;
  private final ObjectMapper mapper;
  private final MarketApiBudget budget;
  private final Clock clock;
  private final String coupangAccount;
  private final String naverAccount;
  private final String coupangAccess;
  private final String coupangSecret;
  private final String adKey;
  private final String adSecret;
  private final String customer;
  private final String hubId;
  private final String hubKey;
  private final LinkedHashMap<String, CachedResponse> cache = new LinkedHashMap<>(16, 0.75f, true);

  public MarketApiClient(RestClient http, ObjectMapper mapper, JdbcTemplate budgets, Clock clock,
      String coupangAccount, String naverAccount,
      String coupangAccess, String coupangSecret, String adKey, String adSecret, String customer,
      String hubId, String hubKey, boolean requireSharedPolicy) {
    this.http = http;
    this.mapper = mapper;
    this.budget = new MarketApiBudget(budgets, requireSharedPolicy);
    this.clock = clock;
    this.coupangAccount = coupangAccount;
    this.naverAccount = naverAccount;
    this.coupangAccess = coupangAccess;
    this.coupangSecret = coupangSecret;
    this.adKey = adKey;
    this.adSecret = adSecret;
    this.customer = customer;
    this.hubId = hubId;
    this.hubKey = hubKey;
  }

  public void verifyPolicies(boolean screening) {
    budget.verify(coupangAccount, "default", null);
    budget.verify(naverAccount, "ad", null);
    budget.verify(naverAccount, "trend", "hub");
    budget.verify(naverAccount, "hub", null);
    if (screening) {
      budget.verify(naverAccount, "shopping", "hub");
      budget.screeningTrendAvailable(naverAccount);
    }
  }

  public JsonNode products(String keyword) {
    return cached("products:" + keyword, () -> {
      budget.reserve(coupangAccount, "default");
      String query = "keyword=" + encode(keyword) + "&limit=10";
      String date = COUPANG_DATE.format(clock.instant());
      String signature = HexFormat.of().formatHex(sign(coupangSecret, date + "GET" + COUPANG_SEARCH + query));
      String auth = "CEA algorithm=HmacSHA256,access-key=" + coupangAccess + ",signed-date=" + date
          + ",signature=" + signature;
      try {
        var response = request(http.get().uri(URI.create("https://api-gateway.coupang.com" + COUPANG_SEARCH + "?" + query))
            .header("Authorization", auth), coupangAccount, "default");
        String code = response.path("rCode").asText();
        if ("403".equals(code) || "429".equals(code)) block(coupangAccount, "default");
        if (!"0".equals(code)) throw new ProviderResponseException("Coupang search response failed");
        return requireArray(response.path("data").path("productData"));
      } catch (ProviderResponseException | RestClientException ex) {
        throw new CoupangSearchUnavailable(ex);
      }
    });
  }

  public JsonNode keywords(String keyword) {
    String hint = keyword.replaceAll("(?U)[\\s,]+", "");
    if (hint.isEmpty()) return JsonNodeFactory.instance.arrayNode();
    return keywordHints(hint);
  }

  public JsonNode keywordBatch(List<String> hints) {
    if (hints.isEmpty() || hints.size() > 5 || hints.stream().anyMatch(h -> h.isBlank() || h.contains(","))) {
      throw new IllegalArgumentException("Invalid keyword batch");
    }
    return keywordHints(String.join(",", hints));
  }

  private JsonNode keywordHints(String hint) {
    return cached("keywords:" + hint, () -> {
      budget.reserve(naverAccount, "ad");
      String timestamp = Long.toString(clock.millis());
      String signature = Base64.getEncoder().encodeToString(sign(adSecret, timestamp + ".GET." + SEARCH_AD));
      var uri = URI.create("https://api.searchad.naver.com" + SEARCH_AD + "?hintKeywords=" + encode(hint)
          + "&includeHintKeywords=1&showDetail=1");
      var response = request(http.get().uri(uri).header("X-Timestamp", timestamp).header("X-API-KEY", adKey)
          .header("X-Customer", customer).header("X-Signature", signature), naverAccount, "ad");
      return requireArray(response.path("keywordList"));
    });
  }

  public JsonNode trend(String keyword, LocalDate start, LocalDate end, String unit) {
    return cached("trend:" + unit + ":" + start + ":" + end + ":" + keyword, () -> {
      var payload = Map.of("startDate", start.toString(), "endDate", end.toString(), "timeUnit", unit,
          "keywordGroups", List.of(Map.of("groupName", keyword, "keywords", List.of(keyword))));
      var results = hub("trend", "/search-trend/v1/search", payload);
      if (results.size() != 1) throw new IllegalStateException("Invalid DataLab group response");
      return requireArray(results.get(0).path("data"));
    });
  }

  public JsonNode screeningTrends(List<String> keywords, LocalDate end) {
    if (keywords.isEmpty() || keywords.size() > 5) throw new IllegalArgumentException("Invalid trend batch");
    var groups = keywords.stream().map(k -> Map.of("groupName", k, "keywords", List.of(k))).toList();
    return cached("screen:" + end + ":" + mapper.valueToTree(keywords), () -> {
      if (!budget.screeningTrendAvailable(naverAccount)) throw new ScreeningTrendLimit();
      return hub("trend", "/search-trend/v1/search", Map.of("keywordGroups", groups,
          "startDate", end.minusYears(1).minusDays(27).toString(), "endDate", end.toString(), "timeUnit", "date"));
    });
  }

  public JsonNode shopping(String keyword, String category, LocalDate end) {
    return cached("shopping:" + end + ":" + category + ":" + keyword, () -> {
      var results = hub("shopping", "/shopping/v1/category/keywords", Map.of("category", category,
          "keyword", List.of(Map.of("name", keyword, "param", List.of(keyword))),
          "startDate", end.minusYears(1).minusDays(27).toString(), "endDate", end.toString(), "timeUnit", "date"));
      if (results.size() != 1 || !keyword.equals(results.get(0).path("title").asText())) {
        throw new ProviderResponseException("Invalid shopping group");
      }
      return requireArray(results.get(0).path("data"));
    });
  }

  private JsonNode hub(String api, String path, Map<String, ?> body) {
    budget.reserve(naverAccount, api);
    var response = request(http.post().uri("https://naverapihub.apigw.ntruss.com" + path)
        .header("X-NCP-APIGW-API-KEY-ID", hubId).header("X-NCP-APIGW-API-KEY", hubKey)
        .contentType(MediaType.APPLICATION_JSON).body(body), naverAccount, api);
    return requireArray(response.path("results"));
  }

  public static final class ScreeningTrendLimit extends RuntimeException {}

  private JsonNode request(RestClient.RequestHeadersSpec<?> request, String account, String api) {
    return request.exchange((sent, response) -> {
      int status = response.getStatusCode().value();
      if (status == 403 || status == 429) block(account, api);
      if (status != 200) throw new ProviderResponseException("Market API HTTP status " + status);
      var body = mapper.readTree(response.getBody());
      if (body == null || !body.isObject()) throw new ProviderResponseException("Invalid market API response");
      return body;
    });
  }

  private void block(String account, String api) {
    budget.block(account, api);
    throw new ProviderResponseException("Market API access restricted");
  }

  private JsonNode cached(String key, Supplier<JsonNode> loader) {
    synchronized (cache) {
      var old = cache.get(key);
      if (old != null && old.expiresAt().isAfter(clock.instant())) return old.body();
    }
    var body = loader.get();
    synchronized (cache) {
      cache.put(key, new CachedResponse(body, clock.instant().plus(CACHE_TTL)));
      if (cache.size() > CACHE_LIMIT) cache.pollFirstEntry();
    }
    return body;
  }

  private static JsonNode requireArray(JsonNode node) {
    if (!node.isArray()) throw new ProviderResponseException("Invalid market API response data");
    return node;
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static byte[] sign(String secret, String value) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Cannot sign market API request", ex);
    }
  }

  private record CachedResponse(JsonNode body, Instant expiresAt) {}

  private static final class ProviderResponseException extends IllegalStateException {
    ProviderResponseException(String message) {
      super(message);
    }
  }

  public static final class CoupangSearchUnavailable extends IllegalStateException {
    private CoupangSearchUnavailable(RuntimeException cause) {
      super("Coupang search is unavailable", cause);
    }
  }

  public static final class DataLabDailyLimit extends RuntimeException {}
}
