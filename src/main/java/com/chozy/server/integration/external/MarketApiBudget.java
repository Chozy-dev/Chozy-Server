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

  void verify(String account, String api, String parent) {
    var ready = jdbc.queryForObject("""
        SELECT EXISTS (
            SELECT 1 FROM public.api_budget_policy
            WHERE account=? AND api=? AND shared_api IS NOT DISTINCT FROM ?
              AND platform_integrated AND NOT blocked AND limits <> '{}'::jsonb
        ) AND has_function_privilege(to_regprocedure('public.reserve_api_call(text,text,boolean)'), 'EXECUTE')
          AND has_function_privilege(to_regprocedure('public.block_api_account(text,text)'), 'EXECUTE')
        """, Boolean.class, account, api, parent);
    if (!Boolean.TRUE.equals(ready)) throw new IllegalStateException("Unavailable shared policy: " + api);
  }

  // Leave the rest of today's shared HUB allowance to analyses and scheduled collection.
  boolean screeningTrendAvailable(String account) {
    return Boolean.TRUE.equals(jdbc.queryForObject("""
        SELECT coalesce(bool_and(coalesce(u.reserved, 0) + 1 <= (p.limits->>'day')::numeric * 0.60), false)
          FROM public.api_budget_policy p
          LEFT JOIN public.api_budget_usage u ON u.account=p.account AND u.api=p.api AND u.kind='day'
            AND u.period_start=date_trunc('day', now() AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'Asia/Seoul'
         WHERE p.account=? AND p.api IN ('trend','hub') AND p.limits->>'day' IS NOT NULL
        """, Boolean.class, account));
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
        String parent = ("trend".equals(api) || "shopping".equals(api)) ? "hub" : null;
        result = jdbc.queryForObject(RESERVATION_GUARD + REQUIRE_SHARED_POLICY + RESERVE,
            String.class, account, api, parent, account, api);
      } else {
        result = jdbc.queryForObject(RESERVATION_GUARD + RESERVE, String.class, account, api);
      }
      if (!"interval".equals(result) && !"exhausted:second".equals(result)) break;
    }
    if ("trend".equals(api) && "exhausted:day".equals(result)) throw new MarketApiClient.DataLabDailyLimit();
    if (!"reserved".equals(result)) throw new IllegalStateException("Market call budget unavailable");
  }

  void block(String account, String api) {
    jdbc.queryForObject("SELECT public.block_api_account(?, ?)", String.class, account, api);
  }
}
