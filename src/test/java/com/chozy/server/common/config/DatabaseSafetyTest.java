package com.chozy.server.common.config;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class DatabaseSafetyTest {
  final DatabaseSafetyEnvironmentPostProcessor guard = new DatabaseSafetyEnvironmentPostProcessor();

  private MockEnvironment production() {
    var env = new MockEnvironment();
    env.setActiveProfiles("prod", "database");
    org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor.applyTo(env);
    return env;
  }

  @Test
  void acceptsProductionDefaults() {
    assertThatCode(() -> guard.postProcessEnvironment(production(), null)).doesNotThrowAnyException();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
      "spring.jpa.hibernate.ddl-auto,update", "spring.sql.init.mode,always",
      "spring.jpa.generate-ddl,true", "spring.jpa.properties.hibernate.hbm2ddl.auto,create",
      "spring.jpa.properties.jakarta.persistence.schema-generation.database.action,drop",
      "OPENAPI_PUBLIC,true", "app.security.limit.enabled,false"
  })
  void rejectsUnsafeProductionOverrides(String key, String value) {
    var env = production().withProperty(key, value);
    assertThatIllegalStateException().isThrownBy(() -> guard.postProcessEnvironment(env, null));
  }

  @Test
  void productionMigrationIsRejectedBeforeConnecting() {
    var env = production().withProperty("spring.flyway.enabled", "true");
    assertThatIllegalStateException().isThrownBy(() -> guard.postProcessEnvironment(env, null));
  }

  @Test
  void missingPasswordAndProductionDevMixAreRejected() {
    var env = new MockEnvironment()
        .withProperty("spring.datasource.url", "jdbc:postgresql://127.0.0.1:55432/chozy_spring_dev")
        .withProperty("spring.datasource.username", "chozy_spring_dev");
    env.setActiveProfiles("dbdev");
    assertThatIllegalStateException().isThrownBy(() -> guard.postProcessEnvironment(env, null));
    env.setProperty("spring.datasource.password", "test-only");
    env.setActiveProfiles("prod", "dbdev");
    assertThatIllegalStateException().isThrownBy(() -> guard.postProcessEnvironment(env, null));
  }

  @Test
  void unsafeDevTargetAndMixedProfilesAreRejected() {
    var env = new MockEnvironment().withProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/production");
    env.setActiveProfiles("dbdev");
    assertThatIllegalStateException().isThrownBy(() -> guard.postProcessEnvironment(env, null));
    env.setActiveProfiles("offline", "database");
    assertThatIllegalStateException().isThrownBy(() -> guard.postProcessEnvironment(env, null));
  }

  @Test
  void isolatedDevTargetIsAcceptedButAlternateFlywayTargetIsRejected() {
    var env = new MockEnvironment()
        .withProperty("spring.datasource.url", "jdbc:postgresql://127.0.0.1:55432/chozy_spring_dev")
        .withProperty("spring.datasource.username", "chozy_spring_dev")
        .withProperty("spring.datasource.password", "test-only")
        .withProperty("spring.flyway.enabled", "true");
    env.setActiveProfiles("dbdev");
    assertThatCode(() -> guard.postProcessEnvironment(env, null)).doesNotThrowAnyException();
    env.setProperty("spring.flyway.url", "jdbc:postgresql://localhost:5432/production");
    assertThatIllegalStateException().isThrownBy(() -> guard.postProcessEnvironment(env, null));
  }
}
