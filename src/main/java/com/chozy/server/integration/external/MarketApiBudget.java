package com.chozy.server.integration.external;

import java.time.Duration;
import org.springframework.jdbc.core.JdbcTemplate;

final class MarketApiBudget {
  private static final String RESERVATION_GUARD = """
      SELECT CASE WHEN NOT coalesce(has_function_privilege(
          to_regprocedure('public.block_api_account(text,text)'), 'EXECUTE'), false)
          THEN 'runtime_budget_guard_unavailable'
      """;
  private static final String RESERVE = "ELSE public.reserve_api_call(?, ?, true) END";
  private static final String REQUIRE_SHARED_POLICY = """
      WHEN NOT EXISTS (
          SELECT 1 FROM public.api_budget_policy
          WHERE account = ? AND api = ? AND shared_api IS NOT DISTINCT FROM ?
      ) THEN 'shared_policy_missing'
      """;

  private final JdbcTemplate jdbc;
  private final boolean requireSharedPolicy;

  MarketApiBudget(JdbcTemplate jdbc, boolean requireSharedPolicy) {
    this.jdbc = jdbc;
    this.requireSharedPolicy = requireSharedPolicy;
  }

  void reserve(String account, String api) {
    String result = null;
    for (int attempt = 0; attempt < 3; attempt++) {
      if (attempt > 0) {
        try {
          Thread.sleep(Duration.ofSeconds(1));
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Market reservation interrupted", ex);
        }
      }
      if (requireSharedPolicy) {
        String parent = "trend".equals(api) ? "hub" : null;
        result = jdbc.queryForObject(RESERVATION_GUARD + REQUIRE_SHARED_POLICY + RESERVE,
            String.class, account, api, parent, account, api);
      } else {
        result = jdbc.queryForObject(RESERVATION_GUARD + RESERVE, String.class, account, api);
      }
      if (!"interval".equals(result)) break;
    }
    if ("trend".equals(api) && "exhausted:day".equals(result)) throw new MarketApiClient.DataLabDailyLimit();
    if (!"reserved".equals(result)) throw new IllegalStateException("Market call budget unavailable");
  }

  void block(String account, String api) {
    jdbc.queryForObject("SELECT public.block_api_account(?, ?)", String.class, account, api);
  }
}
