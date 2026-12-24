package com.chozy.server.home.config;

import com.chozy.server.home.dto.RecommendedProducts.Source;
import com.chozy.server.home.service.CoupangBestReader;
import com.chozy.server.home.service.NaverSeasonReader;
import com.chozy.server.home.service.RecommendedProductReader;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile({"database", "dbdev"})
@ConditionalOnProperty(name = "app.home.verify-on-startup", havingValue = "true")
record HomePublicationCheck(RecommendedProductReader supply, CoupangBestReader coupang, NaverSeasonReader naver)
    implements ApplicationRunner {
  @Override
  public void run(ApplicationArguments args) {
    for (var source : Source.values()) {
      supply.latest(source, 1).filter(p -> !p.items().isEmpty())
          .orElseThrow(() -> new IllegalStateException("Missing supply publication for " + source));
    }
    coupang.latest().filter(p -> p.categories().stream().anyMatch(c -> !c.items().isEmpty()))
        .orElseThrow(() -> new IllegalStateException("Missing Coupang best products"));
    naver.latest(true).filter(p -> p.themes().stream().anyMatch(t -> !t.items().isEmpty()))
        .filter(p -> p.comparison() != null && p.snapshotDate().equals(p.comparison().snapshotDate()))
        .orElseThrow(() -> new IllegalStateException("Missing comparable Naver and Coupang publications"));
  }
}
