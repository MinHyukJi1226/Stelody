package com.stelody;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

@Testcontainers
@Tag("integration")
class InitialSchemaRefreshIntegrationTest {
  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:17.6-alpine")
          .withInitScript("db/create-test-roles.sql")
          .withCopyFileToContainer(
              MountableFile.forHostPath(Path.of("tools").toAbsolutePath()), "/opt/backend/tools")
          .withCopyFileToContainer(
              MountableFile.forHostPath(
                  Path.of("src/main/resources/db/migration/V1__initial_schema.sql")
                      .toAbsolutePath()),
              "/opt/backend/src/main/resources/db/migration/V1__initial_schema.sql");

  @BeforeAll
  static void python() throws Exception {
    assertThat(postgres.execInContainer("apk", "add", "--no-cache", "python3").getExitCode())
        .isZero();
  }

  String url(String name) {
    return "jdbc:postgresql://"
        + postgres.getHost()
        + ":"
        + postgres.getMappedPort(5432)
        + "/"
        + name;
  }

  JdbcTemplate db(String name) {
    return new JdbcTemplate(
        new DriverManagerDataSource(url(name), "stelody_migrator", "test-migrator"));
  }

  org.flywaydb.core.api.configuration.FluentConfiguration flyway(String name) {
    // This suite verifies the V1 refresh tool, before subsequent application migrations.
    return Flyway.configure()
        .target("1")
        .dataSource(url(name), "stelody_migrator", "test-migrator")
        .schemas("app", "session")
        .defaultSchema("app")
        .placeholders(Map.of("runtimeRole", "stelody_app"));
  }

  JdbcTemplate original(String name) {
    new JdbcTemplate(
            new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()))
        .execute("CREATE DATABASE " + name + " OWNER stelody_migrator");
    flyway(name).locations(OriginalInitialSchema.location()).load().migrate();
    var db = db(name);
    db.execute(
        "INSERT INTO app.app_user(id,google_subject,email) VALUES('00000000-0000-0000-0000-000000000001','keep','keep@example.invalid');"
            + "INSERT INTO app.song_entry(id,title,search_title,song_type,visibility,version) VALUES('00000000-0000-0000-0000-000000000002','keep','keep','COVER','HIDDEN',7);"
            + "INSERT INTO app.favorite(user_id,song_id) VALUES('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002');"
            + "INSERT INTO app.playlist(id,user_id,name,created_at,updated_at) VALUES('00000000-0000-0000-0000-000000000003','00000000-0000-0000-0000-000000000001','keep',now(),now());");
    return db;
  }

  Map<String, List<String>> data(JdbcTemplate db) {
    var out = new TreeMap<String, List<String>>();
    for (var table :
        db.queryForList(
            "SELECT schemaname||'.'||tablename FROM pg_tables WHERE schemaname IN ('app','session') AND tablename<>'flyway_schema_history' ORDER BY 1",
            String.class))
      out.put(
          table,
          db.queryForList(
              "SELECT to_jsonb(t)::text FROM " + table + " t ORDER BY to_jsonb(t)::text",
              String.class));
    return out;
  }

  org.testcontainers.containers.Container.ExecResult command(String name, String... flags)
      throws Exception {
    var args =
        new ArrayList<>(
            List.of(
                "env",
                "PGHOST=127.0.0.1",
                "PGDATABASE=" + name,
                "PGUSER=stelody_migrator",
                "PGPASSWORD=test-migrator",
                "python3",
                "/opt/backend/tools/refresh_initial_schema.py",
                "--database=" + name,
                "--runtime-role=stelody_app"));
    args.addAll(List.of(flags));
    return postgres.execInContainer(args.toArray(String[]::new));
  }

  String[] apply(String name) {
    return new String[] {
      "--apply",
      "--services-stopped",
      "--backup-reference=isolated-verified-backup",
      "--history-backup=/tmp/" + name + "-history.json"
    };
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void alignsSqlAndBaselineV1WithoutChangingAnyApplicationRows(boolean baseline) throws Exception {
    String name = baseline ? "baseline_initial" : "sql_initial";
    var db = original(name);
    if (baseline)
      db.execute(
          "DELETE FROM app.flyway_schema_history; INSERT INTO app.flyway_schema_history(installed_rank,version,description,type,script,checksum,installed_by,execution_time,success) VALUES(1,'1','Stelody squashed V1 (legacy V35)','BASELINE','V1__initial_schema.sql',NULL,current_user,0,true)");
    var before = data(db);
    var history =
        db.queryForList("SELECT * FROM app.flyway_schema_history ORDER BY installed_rank");
    var check = command(name);
    assertThat(check.getExitCode()).as(check.getStderr()).isZero();
    assertThat(check.getStdout()).contains("READY_TO_REFRESH_INITIAL_SCHEMA");
    assertThat(db.queryForList("SELECT * FROM app.flyway_schema_history ORDER BY installed_rank"))
        .isEqualTo(history);
    assertThat(command(name, "--apply").getExitCode()).isNotZero();
    try (var active = DriverManager.getConnection(url(name), "stelody_app", "test-runtime")) {
      assertThat(command(name, apply(name)).getExitCode()).isNotZero();
    }
    var done = command(name, apply(name + "_retry"));
    // The database name must match; use a new history path after the guarded failed attempt.
    assertThat(done.getExitCode()).as(done.getStdout() + done.getStderr()).isZero();
    assertThat(done.getStdout()).contains("INITIAL_SCHEMA_REFRESHED");
    assertThat(data(db)).isEqualTo(before);
    assertThat(
            db.queryForObject(
                "SELECT max(version) FROM app.flyway_schema_history WHERE success", String.class))
        .isEqualTo("1");
    flyway(name).load().validate();
    assertThat(flyway(name).load().migrate().migrationsExecuted).isZero();
    var repeated = command(name);
    assertThat(repeated.getExitCode()).as(repeated.getStdout() + repeated.getStderr()).isZero();
    assertThat(repeated.getStdout()).contains("CURRENT_INITIAL_SCHEMA");
    if (baseline)
      assertThat(db.queryForList("SELECT * FROM app.flyway_schema_history ORDER BY installed_rank"))
          .isEqualTo(history);
  }

  @Test
  void checksumTamperingAndTransactionFailureCannotPartiallyAddTheFunction() throws Exception {
    var db = original("rollback_initial");
    var before = data(db);
    db.execute(
        "CREATE FUNCTION app.reject_initial_history() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'reject test history'; END $$; CREATE TRIGGER reject_initial_history BEFORE UPDATE ON app.flyway_schema_history FOR EACH ROW EXECUTE FUNCTION app.reject_initial_history();");
    var failed = command("rollback_initial", apply("rollback_initial"));
    assertThat(failed.getExitCode()).isNotZero();
    assertThat(
            db.queryForObject(
                "SELECT to_regprocedure('app.publish_member_cover(uuid,timestamptz,jsonb,text,text,boolean,uuid,boolean)') IS NULL",
                Boolean.class))
        .isTrue();
    assertThat(data(db)).isEqualTo(before);
    flyway("rollback_initial").locations(OriginalInitialSchema.location()).load().validate();
    db.execute(
        "DROP TRIGGER reject_initial_history ON app.flyway_schema_history; UPDATE app.flyway_schema_history SET checksum=0 WHERE version='1'");
    assertThat(command("rollback_initial").getExitCode()).isNotZero();
    assertThat(data(db)).isEqualTo(before);
  }
}
