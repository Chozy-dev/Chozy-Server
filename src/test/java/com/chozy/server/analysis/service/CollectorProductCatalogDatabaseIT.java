package com.chozy.server.analysis.service;

import static org.assertj.core.api.Assertions.*;
import com.chozy.server.analysis.dto.AnalysisSource;
import com.chozy.server.support.AccountPostgresITSupport;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;

class CollectorProductCatalogDatabaseIT extends AccountPostgresITSupport {
  @Autowired DataSource dataSource;

  @Test
  void readsOnlyCurrentPresentOptionsAndTracksConfirmedOutages() {
    transactions.executeWithoutResult(tx -> {
      tx.setRollbackOnly();
      var db = new JdbcTemplate(dataSource);
      db.execute("""
          CREATE TABLE public.products(id bigint, platform text, external_product_id text, product_name text,
            image_url text, seller_nickname text, options_complete boolean, sellable boolean, shipping_fee numeric,
            shipping_payment text, current_supply_price numeric, supply_price_status text, stock_quantity numeric,
            status text, current_observed_at timestamptz)
          """);
      db.execute("""
          CREATE TABLE public.product_options(id bigint, product_id bigint, source_option_id text, option_name text,
            price numeric, price_meaning text, price_confidence text, stock_quantity numeric, status text,
            last_observed_at timestamptz, membership_status text)
          """);
      db.execute("""
          INSERT INTO public.products VALUES (1,'domeggook','123','물병',null,null,true,true,0,'FREE',
            null,'unresolved',null,'판매중',now());
          INSERT INTO public.product_options VALUES
            (1,1,'001','빨강',3000,'final','source_contract',4,'available',now(),'present'),
            (2,1,'002','파랑',3500,'final','source_contract',0,'soldout',now(),'present'),
            (3,1,'003','초록',null,'unknown','unresolved',null,null,now(),'missing')
          """);
      var catalog = new CollectorProductCatalog(db);
      var source = AnalysisSource.DOMEME;
      assertThat(catalog.find(source, "123").orElseThrow().options()).hasSize(1);
      var tracked = catalog.tracking(source, "123").orElseThrow();
      assertThat(tracked.options()).hasSize(2);
      assertThat(tracked.options().getLast().stockQuantity()).isZero();
      assertThat(tracked.basePrice()).isNull();
      db.execute("UPDATE public.products SET current_observed_at=now()-interval '2 days'");
      assertThatThrownBy(() -> catalog.find(source, "123")).hasMessage("R003");
      String file = System.getenv("CHOZY_TEST_REPLAY");
      if (file != null) replay(db, catalog, java.nio.file.Path.of(file));
    });
  }

  private static void replay(JdbcTemplate db, CollectorProductCatalog catalog, java.nio.file.Path file) {
    String json;
    try {
      json = java.nio.file.Files.readString(file);
    } catch (java.io.IOException ex) {
      throw new java.io.UncheckedIOException(ex);
    }
    db.execute("TRUNCATE public.products, public.product_options");
    db.update("INSERT INTO public.products SELECT * FROM jsonb_populate_recordset(null::public.products, ?::jsonb->'products')", json);
    db.update("INSERT INTO public.product_options SELECT * FROM jsonb_populate_recordset(null::public.product_options, ?::jsonb->'options')", json);
    var ids = db.queryForList("SELECT external_product_id FROM public.products", String.class);
    assertThat(ids).isNotEmpty();
    // Replay the original parent/option time offsets relative to the test transaction.
    db.execute("""
        UPDATE public.product_options o SET last_observed_at=now()+(o.last_observed_at-p.current_observed_at)
        FROM public.products p WHERE p.id=o.product_id
        """);
    db.execute("UPDATE public.products SET current_observed_at=now()");
    for (String id : ids) {
      var product = catalog.find(AnalysisSource.OWNERCLAN, id).orElseThrow();
      assertThat(product.options()).isNotEmpty();
      assertThat(product.basePrice()).isEqualByComparingTo(db.queryForObject(
          "SELECT current_supply_price FROM public.products WHERE external_product_id=?", java.math.BigDecimal.class, id));
    }
    System.out.println("Verified archived Collector products: " + ids.size());
  }
}
