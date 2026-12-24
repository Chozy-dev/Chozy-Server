package com.chozy.server.analysis.service;

import jakarta.validation.constraints.NotBlank;
import java.util.Properties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.validation.annotation.Validated;

@Configuration(proxyBeanMethods = false)
@Profile({"database", "dbdev"})
@ConditionalOnProperty(name = "app.analysis.catalog.enabled", havingValue = "true")
@EnableConfigurationProperties(CollectorCatalogConfiguration.Settings.class)
class CollectorCatalogConfiguration {
  @Bean
  UrlProductCatalog urlProductCatalog(Settings settings) {
    var source = new DriverManagerDataSource(settings.dbUrl(), settings.dbUsername(), settings.dbPassword());
    var options = new Properties();
    options.setProperty("connectTimeout", "4");
    options.setProperty("socketTimeout", "6");
    options.setProperty("options", "-c statement_timeout=4000 -c default_transaction_read_only=on");
    source.setConnectionProperties(options);
    return new CollectorProductCatalog(new JdbcTemplate(source));
  }

  @Bean
  @ConditionalOnProperty(name = "app.analysis.market.enabled", havingValue = "true")
  UrlAnalysisEngine urlAnalysisEngine(UrlProductCatalog catalog, MarketManualAnalysisEngine market) {
    return new MarketUrlAnalysisEngine(catalog, market);
  }

  @ConfigurationProperties("app.analysis.catalog")
  @Validated
  record Settings(@NotBlank String dbUrl, @NotBlank String dbUsername, @NotBlank String dbPassword) {
    @Override
    public String toString() {
      return "CollectorCatalogSettings";
    }
  }
}
