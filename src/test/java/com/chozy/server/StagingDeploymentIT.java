package com.chozy.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Only the disposable container is eligible for migration, dump and restore. */
class StagingDeploymentIT {
  private static final String ORIGIN = "https://front.example.test";
  private final ObjectMapper json = new ObjectMapper();
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private String base;

  @Test
  void restoredDatabaseServesThePackagedJarWithRuntimeGrants(@TempDir Path work) throws Exception {
    String ownerPassword = UUID.randomUUID().toString();
    String runtimePassword = UUID.randomUUID().toString();
    String password = UUID.randomUUID().toString();
    try (var db = new PostgreSQLContainer<>("postgres:16").withDatabaseName("candidate")
        .withPassword(UUID.randomUUID().toString())) {
      db.start();
      try (var admin = db.createConnection(""); var sql = admin.createStatement()) {
        sql.execute("CREATE ROLE migrator LOGIN PASSWORD '" + ownerPassword + "'");
        sql.execute("CREATE ROLE app_runtime LOGIN PASSWORD '" + runtimePassword + "'");
        sql.execute("GRANT CREATE ON DATABASE candidate TO migrator");
        sql.execute("CREATE DATABASE restored");
      }
      var flyway = Flyway.configure().dataSource(db.getJdbcUrl(), "migrator", ownerPassword)
          .locations("classpath:db/migration/chozy").schemas("chozy").cleanDisabled(true).load();
      flyway.migrate();
      flyway.validate();
      try (var admin = db.createConnection(""); var sql = admin.createStatement()) {
        sql.execute("REVOKE CREATE ON DATABASE candidate FROM migrator");
      }
      try (var owner = DriverManager.getConnection(db.getJdbcUrl(), "migrator", ownerPassword);
           var insert = owner.prepareStatement("""
               INSERT INTO chozy.members(login_id,password_hash,nickname,email,terms_agreed_at,privacy_agreed_at)
               VALUES ('stage',?,'stage','stage@example.test',now(),now())
               """)) {
        insert.setString(1, new BCryptPasswordEncoder(12).encode(password));
        insert.executeUpdate();
      }
      db.copyFileToContainer(MountableFile.forHostPath("deploy/runtime-grants.sql"), "/tmp/grants.sql");
      assertGrantsDenied(db, "migrator");
      try (var owner = DriverManager.getConnection(db.getJdbcUrl(), "migrator", ownerPassword);
           var sql = owner.createStatement()) {
        for (String privilege : List.of("INSERT ON chozy.members", "DELETE ON chozy.members",
            "INSERT (login_id) ON chozy.members", "UPDATE (success) ON chozy.flyway_schema_history")) {
          sql.execute("GRANT " + privilege + " TO app_runtime");
          assertGrantsDenied(db, "app_runtime");
          sql.execute("REVOKE " + privilege + " FROM app_runtime");
        }
      }
      run(db, "psql", "-X", "-U", "migrator", "-d", "candidate", "-v", "runtime=app_runtime",
          "-f", "/tmp/grants.sql");
      run(db, "pg_dump", "-U", db.getUsername(), "-Fc", "-f", "/tmp/test.dump", "candidate");
      run(db, "pg_restore", "-U", db.getUsername(), "-e", "-d", "restored", "/tmp/test.dump");
      String restored = db.getJdbcUrl().replace("/candidate", "/restored");
      try (var runtime = DriverManager.getConnection(restored, "app_runtime", runtimePassword);
           var sql = runtime.createStatement();
           var result = sql.executeQuery("""
               SELECT current_database() = 'restored'
                 AND NOT has_schema_privilege('chozy','CREATE')
                 AND NOT has_table_privilege('chozy.flyway_schema_history','UPDATE,DELETE,INSERT')
                 AND NOT has_table_privilege('chozy.members','INSERT,DELETE')
                 AND has_table_privilege('chozy.favorite_observations','SELECT')
                 AND has_table_privilege('chozy.favorite_observations','INSERT')
               """)) {
        assertThat(result.next() && result.getBoolean(1)).isTrue();
      }
      verifyJar(work, restored, runtimePassword, password);
    }
  }

  private void assertGrantsDenied(PostgreSQLContainer<?> db, String role) throws Exception {
    var denied = db.execInContainer("psql", "-X", "-U", "migrator", "-d", "candidate",
        "-v", "runtime=" + role, "-f", "/tmp/grants.sql");
    assertThat(denied.getExitCode()).isNotZero();
    assertThat(denied.getStderr()).contains("unprivileged runtime login");
  }

  private void run(PostgreSQLContainer<?> db, String... command) throws Exception {
    var result = db.execInContainer(command);
    assertThat(result.getExitCode()).as(result.getStderr()).isZero();
  }

  @ParameterizedTest
  @CsvSource({
      "OPENAPI_PUBLIC,true,Production requires private API docs and request limits",
      "APP_SECURITY_LIMIT_ENABLED,false,Production requires private API docs and request limits",
      "SPRING_JPA_HIBERNATE_DDL_AUTO,update,Production requires schema validation without initialization",
      "SPRING_FLYWAY_ENABLED,true,Application Flyway is allowed only on dbdev datasource"
  })
  void packagedJarRejectsUnsafeSettingsBeforeConnecting(String key, String value, String reason,
      @TempDir Path work) throws Exception {
    var builder = stagingJar(work, "jdbc:postgresql://127.0.0.1:1/unused", "unused");
    builder.environment().put(key, value);
    Process app = builder.start();
    try {
      assertThat(app.waitFor(45, TimeUnit.SECONDS)).isTrue();
      assertThat(app.exitValue()).isNotZero();
      assertThat(Files.readString(work.resolve("server.log"))).contains(reason).doesNotContain("HikariPool");
    } finally {
      if (app.isAlive()) app.destroyForcibly().waitFor();
    }
  }

  private ProcessBuilder stagingJar(Path work, String url, String dbPassword) throws Exception {
    var builder = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
        "-jar", Path.of(System.getProperty("candidate.jar")).toAbsolutePath().toString())
        .directory(work.toFile()).redirectErrorStream(true).redirectOutput(work.resolve("server.log").toFile());
    var env = builder.environment();
    env.keySet().removeIf(k -> !Set.of("SYSTEMROOT", "TEMP", "TMP", "PATH").contains(k.toUpperCase(Locale.ROOT)));
    byte[] secret = new byte[32];
    new SecureRandom().nextBytes(secret);
    var template = new Properties();
    try (var input = Files.newInputStream(Path.of("deploy/staging.env.example"))) {
      template.load(input);
    }
    template.forEach((key, value) -> env.put(key.toString(), value.toString()));
    assertThat(env.get("SPRING_PROFILES_ACTIVE")).isEqualTo("prod");
    assertThat(env.get("SERVER_ADDRESS")).isEqualTo("127.0.0.1");
    env.putAll(Map.of("SERVER_PORT", "0", "CHOZY_DB_URL", url, "CHOZY_DB_USERNAME", "app_runtime",
        "CHOZY_DB_PASSWORD", dbPassword, "CORS_ALLOWED_ORIGINS", ORIGIN,
        "JWT_SECRET_BASE64", Base64.getEncoder().encodeToString(secret)));
    return builder;
  }

  private void verifyJar(Path work, String url, String dbPassword, String password) throws Exception {
    Path log = work.resolve("server.log");
    Process app = stagingJar(work, url, dbPassword).start();
    try {
      var port = Pattern.compile("Tomcat started on port (\\d+)");
      long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
      while (app.isAlive() && System.nanoTime() < deadline) {
        var match = port.matcher(Files.readString(log));
        if (match.find()) {
          base = "http://127.0.0.1:" + match.group(1);
          break;
        }
        Thread.sleep(250);
      }
      assertThat(base).as("Packaged server did not start within 90 seconds").isNotNull();
      var preflight = HttpRequest.newBuilder(URI.create(base + "/auth/login")).timeout(Duration.ofSeconds(10))
          .header("Origin", ORIGIN).header("Access-Control-Request-Method", "POST")
          .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
      var response = http.send(preflight, HttpResponse.BodyHandlers.discarding());
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).contains(ORIGIN);
      var other = HttpRequest.newBuilder(preflight, (k, v) -> !k.equalsIgnoreCase("Origin"))
          .header("Origin", "https://other.example.test").build();
      assertThat(http.send(other, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
      call("/v3/api-docs", null, null, 401);
      call("/swagger-ui/index.html", null, null, 401);
      call("/auth/signup", Map.of("loginId", "new", "password", password, "nickname", "new",
          "email", "new@example.test", "termsAgreed", true, "privacyAgreed", true), null, 403);
      var login = call("/auth/login", Map.of("loginId", "stage", "password", password), null, 200);
      var tokens = call("/auth/reissue", Map.of("refreshToken", login.required("refreshToken").asText()), null, 200);
      String access = tokens.required("accessToken").asText();
      call("/my/dashboard", null, access, 200);
      call("/favorites", null, access, 200);
      var refresh = Map.of("refreshToken", tokens.required("refreshToken").asText());
      call("/auth/logout", refresh, access, 200);
      call("/auth/reissue", refresh, null, 401);
    } finally {
      app.destroy();
      if (!app.waitFor(10, TimeUnit.SECONDS)) app.destroyForcibly().waitFor();
    }
  }

  private JsonNode call(String path, Map<String, ?> body, String token, int status) throws Exception {
    var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
    if (token != null) request.header("Authorization", "Bearer " + token);
    if (body != null) request.header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
    var result = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertThat(result.statusCode()).as(path).isEqualTo(status);
    return json.readTree(result.body()).path("data");
  }
}
