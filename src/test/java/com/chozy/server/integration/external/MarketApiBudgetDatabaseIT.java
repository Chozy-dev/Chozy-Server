package com.chozy.server.integration.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.PostgreSQLContainer;

class MarketApiBudgetDatabaseIT {
  @Test
  void requiresExecutableBlockFunctionBeforeReservingOrCallingProvider() {
    try (var db = new PostgreSQLContainer<>("postgres:16").withPassword(UUID.randomUUID().toString())) {
      db.start();
      var admin = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
      String password = UUID.randomUUID().toString();
      admin.execute("CREATE ROLE budget_client LOGIN PASSWORD '" + password + "'");
      admin.execute("CREATE SEQUENCE public.reservations");
      admin.execute("""
          CREATE FUNCTION public.reserve_api_call(text, text, boolean) RETURNS text
          LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog
          AS $$SELECT CASE WHEN nextval('public.reservations') > 0 THEN 'reserved' END$$
          """);
      admin.execute("REVOKE EXECUTE ON FUNCTION public.reserve_api_call(text,text,boolean) FROM PUBLIC");
      admin.execute("GRANT EXECUTE ON FUNCTION public.reserve_api_call(text,text,boolean) TO budget_client");

      var budget = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), "budget_client", password));
      var http = RestClient.builder();
      var provider = MockRestServiceServer.bindTo(http).build();
      var client = new MarketApiClient(http.build(), new ObjectMapper(), budget, Clock.systemUTC(), "coupang", "naver",
          "access", "secret", "ad-key", "ad-secret", "customer", "hub-id", "hub-key", false);

      assertThatThrownBy(() -> client.keywords("lantern"))
          .isInstanceOf(IllegalStateException.class).hasMessage("Market call budget unavailable");
      admin.execute("""
          CREATE FUNCTION public.block_api_account(text, text) RETURNS text
          LANGUAGE sql AS $$SELECT 'blocked'::text$$
          """);
      admin.execute("REVOKE EXECUTE ON FUNCTION public.block_api_account(text,text) FROM PUBLIC");
      assertThatThrownBy(() -> client.keywords("lantern"))
          .isInstanceOf(IllegalStateException.class).hasMessage("Market call budget unavailable");
      assertThat(admin.queryForObject("SELECT is_called FROM public.reservations", Boolean.class)).isFalse();
      provider.verify();

      admin.execute("GRANT EXECUTE ON FUNCTION public.block_api_account(text,text) TO budget_client");
      provider.reset();
      provider.expect(requestTo("https://api.searchad.naver.com/keywordstool"
              + "?hintKeywords=lantern&includeHintKeywords=1&showDetail=1"))
          .andRespond(withSuccess("{\"keywordList\":[]}", MediaType.APPLICATION_JSON));
      assertThat(client.keywords("lantern").isArray()).isTrue();
      assertThat(admin.queryForObject("SELECT is_called FROM public.reservations", Boolean.class)).isTrue();
      provider.verify();

      admin.execute("""
          CREATE TABLE public.api_budget_policy(
              account text, api text, shared_api text, PRIMARY KEY(account, api))
          """);
      admin.execute("GRANT SELECT ON public.api_budget_policy TO budget_client");
      admin.execute("INSERT INTO public.api_budget_policy VALUES ('naver', 'trend', NULL)");
      var productionHttp = RestClient.builder();
      var productionProvider = MockRestServiceServer.bindTo(productionHttp).build();
      var production = new MarketApiClient(productionHttp.build(), new ObjectMapper(), budget, Clock.systemUTC(),
          "coupang", "naver", "access", "secret", "ad-key", "ad-secret", "customer", "hub-id", "hub-key", true);
      LocalDate date = LocalDate.of(2026, 1, 1);
      assertThatThrownBy(() -> production.trend("lantern", date, date.plusDays(1), "date"))
          .isInstanceOf(IllegalStateException.class).hasMessage("Market call budget unavailable");
      assertThat(admin.queryForObject("SELECT last_value FROM public.reservations", Long.class)).isEqualTo(1L);
      productionProvider.verify();

      admin.execute("UPDATE public.api_budget_policy SET shared_api='hub' WHERE api='trend'");
      productionProvider.reset();
      productionProvider.expect(requestTo("https://naverapihub.apigw.ntruss.com/search-trend/v1/search"))
          .andRespond(withSuccess("{\"results\":[{\"data\":[]}]}", MediaType.APPLICATION_JSON));
      assertThat(production.trend("lantern", date, date.plusDays(1), "date").isArray()).isTrue();
      assertThat(admin.queryForObject("SELECT last_value FROM public.reservations", Long.class)).isEqualTo(2L);
      productionProvider.verify();
      admin.execute("""
          ALTER TABLE public.api_budget_policy ADD COLUMN limits jsonb DEFAULT '{"day":100}',
            ADD COLUMN platform_integrated boolean DEFAULT true, ADD COLUMN blocked boolean DEFAULT false
          """);
      admin.execute("""
          CREATE TABLE public.api_budget_usage(account text, api text, kind text, period_start timestamptz, reserved bigint)
          """);
      admin.execute("GRANT SELECT ON public.api_budget_usage TO budget_client");
      admin.execute("""
          INSERT INTO public.api_budget_policy(account,api,shared_api) VALUES
          ('naver','hub',null), ('naver','ad',null), ('coupang','default',null)
          """);
      assertThatThrownBy(() -> production.verifyPolicies(true)).hasMessageContaining("shopping");
      admin.execute("INSERT INTO public.api_budget_policy(account,api,shared_api) VALUES ('naver','shopping','hub')");
      production.verifyPolicies(true);
      var guard = new MarketApiBudget(budget, true);
      assertThat(guard.screeningTrendAvailable("naver")).isTrue();
      admin.execute("""
          INSERT INTO public.api_budget_usage VALUES
          ('naver','hub','day',date_trunc('day', now() AT TIME ZONE 'Asia/Seoul') AT TIME ZONE 'Asia/Seoul',60)
          """);
      assertThat(guard.screeningTrendAvailable("naver")).isFalse();
      admin.execute("""
          CREATE OR REPLACE FUNCTION public.reserve_api_call(text, text, boolean) RETURNS text
          LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog
          AS $$SELECT CASE WHEN nextval('public.reservations') = 3 THEN 'exhausted:second'
                           ELSE 'reserved' END$$
          """);
      guard.reserve("naver", "shopping");
      assertThat(admin.queryForObject("SELECT last_value FROM public.reservations", Long.class)).isEqualTo(4L);
    }
  }
}
