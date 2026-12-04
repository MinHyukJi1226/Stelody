package com.stelody;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

@Testcontainers
@Tag("integration")
class BackupSchemaIntegrationTest {
  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:17.6-alpine")
          .withInitScript("db/create-test-roles.sql")
          .withCopyFileToContainer(
              MountableFile.forHostPath(Path.of("../infra/backup").toAbsolutePath().normalize()),
              "/opt/stelody-backup")
          .withCopyFileToContainer(
              MountableFile.forHostPath(Path.of("tools").toAbsolutePath()), "/opt/rebaseline")
          .withCopyFileToContainer(
              MountableFile.forHostPath(
                  Path.of("src/main/resources/db/migration/V1__initial_schema.sql")
                      .toAbsolutePath()),
              "/opt/src/main/resources/db/migration/V1__initial_schema.sql");

  @BeforeAll
  static void installPython() throws Exception {
    var installed = postgres.execInContainer("apk", "add", "--no-cache", "python3");
    assertThat(installed.getExitCode()).as(installed.getStderr()).isZero();
  }

  JdbcTemplate jdbc(String database, String user, String password) {
    return new JdbcTemplate(
        new DriverManagerDataSource(
            "jdbc:postgresql://"
                + postgres.getHost()
                + ":"
                + postgres.getMappedPort(5432)
                + "/"
                + database,
            user,
            password));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 2, 3, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 35})
  void realBackupAndIsolatedRestorePreserveProfilesAndPrivateListsAndReplayWithdrawals(int schema)
      throws Exception {
    int version = schema < 19 ? 35 : schema;
    boolean squashed = schema < 19;
    String source = "backup_source_v" + schema, target = "backup_restore_v" + schema;
    var admin = jdbc(postgres.getDatabaseName(), postgres.getUsername(), postgres.getPassword());
    admin.execute("CREATE DATABASE " + source + " OWNER stelody_migrator");
    admin.execute("CREATE DATABASE " + target + " OWNER stelody_migrator");
    var owner = jdbc(source, "stelody_migrator", "test-migrator");
    var cfg =
        Flyway.configure()
            .locations(com.stelody.LegacyMigrations.location())
            .dataSource(
                "jdbc:postgresql://"
                    + postgres.getHost()
                    + ":"
                    + postgres.getMappedPort(5432)
                    + "/"
                    + source,
                "stelody_migrator",
                "test-migrator")
            .schemas("app", "session")
            .defaultSchema("app")
            .placeholders(Map.of("runtimeRole", "stelody_app"));
    if (schema == 1) cfg.locations("classpath:db/migration").target("1").load().migrate();
    else if (schema == 3) cfg.locations("classpath:db/migration").load().migrate();
    else if (schema == 2) cfg.locations(OriginalInitialSchema.location()).load().migrate();
    else cfg.target("19").load().migrate();
    owner.execute(
        "INSERT INTO app.member(id,name,search_name,generation,activity_status,profile_image_url,birthday_month,birthday_day) VALUES('87a9538a-dade-571b-b249-ce12099fd04b','시라유키 히나','시라유키 히나',2,'ACTIVE','https://example.invalid/hina.png',1,5)");
    if (version > 19 && schema != 1 && schema != 2 && schema != 3)
      cfg.target(String.valueOf(version)).load().migrate();
    if (schema == 0) {
      var transitioned =
          postgres.execInContainer(
              "env",
              "PGHOST=127.0.0.1",
              "PGDATABASE=" + source,
              "PGUSER=stelody_migrator",
              "PGPASSWORD=test-migrator",
              "python3",
              "/opt/rebaseline/rebaseline.py",
              "--database=" + source,
              "--runtime-role=stelody_app",
              "--apply",
              "--services-stopped",
              "--backup-reference=isolated-backup",
              "--history-backup=/tmp/" + source + "-history.json");
      assertThat(transitioned.getExitCode()).as(transitioned.getStderr()).isZero();
    }
    owner.execute(
        "INSERT INTO app.app_user(id,google_subject,email) VALUES('00000000-0000-0000-0000-000000000001','keep','keep@example.invalid'),('00000000-0000-0000-0000-000000000002','withdraw','withdraw@example.invalid')");
    owner.execute(
        "INSERT INTO app.song_entry(id,title,search_title,song_type) VALUES('00000000-0000-0000-0000-000000000003','fixture song','fixture song','COVER')");
    owner.execute(
        "INSERT INTO app.song_member(song_id,member_id,position) VALUES('00000000-0000-0000-0000-000000000003','87a9538a-dade-571b-b249-ce12099fd04b',0)");
    owner.execute(
        "INSERT INTO app.favorite(user_id,song_id) SELECT id,'00000000-0000-0000-0000-000000000003'::uuid FROM app.app_user");
    owner.execute(
        "INSERT INTO app.playlist(id,user_id,name,created_at,updated_at) VALUES('00000000-0000-0000-0000-000000000004','00000000-0000-0000-0000-000000000001','keep list',now(),now()),('00000000-0000-0000-0000-000000000005','00000000-0000-0000-0000-000000000002','withdraw list',now(),now())");
    owner.execute(
        "INSERT INTO app.playlist_item(id,playlist_id,song_id,position,added_at) VALUES('00000000-0000-0000-0000-000000000006','00000000-0000-0000-0000-000000000004','00000000-0000-0000-0000-000000000003',0,now())");
    owner.execute(
        "INSERT INTO session.spring_session(primary_id,session_id,creation_time,last_access_time,max_inactive_interval,expiry_time,principal_name) VALUES('fixture-primary','fixture-session',1,1,1800,1800001,'keep')");
    owner.execute(
        "INSERT INTO app.youtube_connection(user_id,generation,status,access_token,refresh_token,expires_at) VALUES('00000000-0000-0000-0000-000000000001',gen_random_uuid(),'CONNECTED','test-access','test-refresh',now()+interval '1 hour')");
    if (version >= 24)
      owner.execute(
          "INSERT INTO app.youtube_authorization(user_id,generation,state_hash,session_hash,verifier,nonce,expires_at,return_path,callback_client,callback_uri) VALUES('00000000-0000-0000-0000-000000000001',gen_random_uuid(),'state','session','encrypted-verifier','nonce',now()+interval '5 minutes','/library/youtube','local','http://localhost:5173/api/v1/me/youtube/callback/local')");
    if (version >= 25)
      owner.execute(
          "INSERT INTO app.persistent_login(id,user_id,token_hash,csrf_token,created_at,expires_at) VALUES(gen_random_uuid(),'00000000-0000-0000-0000-000000000001',repeat('a',64),'test-csrf',now(),now()+interval '30 days')");
    if (version >= 26)
      owner.execute(
          "INSERT INTO app.withdrawal_result(id,user_id,token_hash,status) VALUES(gen_random_uuid(),'00000000-0000-0000-0000-000000000001',repeat('b',64),'PREPARED')");
    if (version >= 27) {
      owner.execute(
          "INSERT INTO app.video(id,song_id,youtube_id,channel_id,video_kind,availability,source_title,source_observed_at,status_observed_at) SELECT '00000000-0000-0000-0000-000000000007','00000000-0000-0000-0000-000000000003','YT000000007',id,'OFFICIAL_COVER','PUBLIC','fixture',now(),now() FROM app.channel ORDER BY id LIMIT 1");
      owner.execute(
          "INSERT INTO app.review_item(id,youtube_id,channel_id,source_observed_at,availability,disposition,suggested_type,rule_version,decision_reason,review_status,registered_video_id,first_seen_at,registered_batch_id,registered_batch_hash) SELECT '00000000-0000-0000-0000-000000000008','YT000000007',channel_id,now()-interval '26 days','PUBLIC','REVIEW','COVER','fixture','fixture','REGISTERED',id,now(),'00000000-0000-0000-0000-000000000009',repeat('c',64) FROM app.video WHERE id='00000000-0000-0000-0000-000000000007'");
    }
    if (version >= 27)
      owner.execute(
          "UPDATE app.review_item SET source_title='archived source',source_published_at=now()-interval '27 days',source_thumbnail_url='https://example.invalid/old.jpg',source_duration_seconds=240,review_note='keep registration',version=3 WHERE id='00000000-0000-0000-0000-000000000008'");
    if (version >= 28) {
      owner.execute(
          "INSERT INTO app.artist(id,name,search_name) VALUES('00000000-0000-0000-0000-000000000010','kept artist','kept artist')");
      owner.execute(
          """
          INSERT INTO app.artist_registration_request(id,actor_id,body_hash,status,artist_id,finished_at)
          VALUES('00000000-0000-0000-0000-000000000011','00000000-0000-0000-0000-000000000001',repeat('a',64),'COMPLETED','00000000-0000-0000-0000-000000000010',now());
          INSERT INTO app.artist_registration_request(id,actor_id,body_hash)
          VALUES('00000000-0000-0000-0000-000000000012','00000000-0000-0000-0000-000000000001',repeat('b',64));
          INSERT INTO app.artist_registration_request(id,actor_id,body_hash,status,artist_id,finished_at,created_at,expires_at)
          VALUES('00000000-0000-0000-0000-000000000013','00000000-0000-0000-0000-000000000001',repeat('c',64),'COMPLETED','00000000-0000-0000-0000-000000000010',now()-interval '2 days',now()-interval '2 days',now()-interval '1 day');
          INSERT INTO app.artist_registration_request(id,actor_id,body_hash,status,error_code,error_status,finished_at)
          VALUES('00000000-0000-0000-0000-000000000014','00000000-0000-0000-0000-000000000002',repeat('d',64),'FAILED','INVALID_CATALOG_REQUEST',400,now());
          """);
    }
    if (version >= 29) {
      owner.execute(
          "INSERT INTO app.video(id,song_id,youtube_id,video_kind,availability,source_title) VALUES('00000000-0000-0000-0000-000000000015','00000000-0000-0000-0000-000000000003','12345678901','OFFICIAL_COVER','PUBLIC','fixture')");
      owner.execute(
          "INSERT INTO app.view_milestone_state(video_id,view_count,observed_at,highest_target,next_check_at) VALUES('00000000-0000-0000-0000-000000000015',100001,now(),100000,now())");
      owner.execute(
          "INSERT INTO app.view_milestone_event(video_id,target,detected_at) VALUES('00000000-0000-0000-0000-000000000015',100000,now())");
    }
    if (version >= 30) {
      assertThat(
              owner.update(
                  """
          INSERT INTO app.youtube_public_schedule(youtube_id,channel_id,title,scheduled_start_at,observed_at)
          SELECT 'schedule001',id,'public schedule',now()+interval '1 day',now()
          FROM app.channel ORDER BY id LIMIT 1
          """))
          .isEqualTo(1);
    }
    owner.execute(
        "INSERT INTO app.channel(id,youtube_id,name,channel_type,collection_enabled) VALUES('00000000-0000-0000-0000-000000000098','UCabcdefghijklmnopqrstuv','backup fixture','EXTERNAL',false)");
    owner.execute(
        """
        INSERT INTO app.review_item(id,youtube_id,channel_id,source_title,source_published_at,
            source_thumbnail_url,source_duration_seconds,source_observed_at,availability,disposition,
            suggested_type,rule_version,decision_reason,review_status,review_note,first_seen_at,version)
        SELECT '00000000-0000-0000-0000-000000000099','OLDREVIEW99',id,
            'REVIEW_CACHE_SECRET',now()-interval '45 days','https://example.invalid/REVIEW_CACHE_SECRET',
            101,now()-interval '40 days','PUBLIC','EXCLUDED','UNKNOWN','fixture','NOT_A_SONG',
            'IGNORED','keep note with tab' || chr(9) || 'and newline' || chr(10) || 'and backslash' || chr(92),now()-interval '40 days',5
        FROM app.channel ORDER BY id LIMIT 1
        """);
    owner.execute(
        "INSERT INTO app.admin_audit(id,review_id,before_status,after_status,after_note,changed_at) VALUES(gen_random_uuid(),'00000000-0000-0000-0000-000000000099','PENDING','IGNORED','durable decision',now())");
    var reviewBefore =
        owner.queryForMap("SELECT * FROM app.review_item WHERE youtube_id='OLDREVIEW99'");
    var videos = owner.queryForList("SELECT * FROM app.video ORDER BY id");
    var profiles = owner.queryForList("SELECT * FROM app.member ORDER BY id");
    var channels = owner.queryForList("SELECT * FROM app.channel ORDER BY id");
    String publicId =
        version >= 35
            ? owner.queryForObject(
                "SELECT public_id FROM app.playlist WHERE name='keep list'", String.class)
            : null;
    if (schema == 3) {
      owner.execute(
          "INSERT INTO app.search_visibility_budget(singleton,quota_day,calls) VALUES(true,CURRENT_DATE,7)");
      owner.execute(
          "INSERT INTO app.search_visibility_check(song_id,video_id,query_hash,song_version,consecutive_misses,attempted_at) SELECT id,'00000000-0000-0000-0000-000000000004'::uuid,repeat('a',64),version,2,CURRENT_TIMESTAMP FROM app.song_entry LIMIT 1");
    }
    String directory = "/tmp/backups-v" + schema;
    var backup =
        postgres.execInContainer(
            "env",
            "PGHOST=127.0.0.1",
            "PGPORT=5432",
            "PGDATABASE=" + source,
            "PGUSER=stelody_migrator",
            "PGPASSWORD=test-migrator",
            "python3",
            "/opt/stelody-backup/database.py",
            "backup",
            "--directory",
            directory);
    assertThat(backup.getExitCode()).as(backup.getStdout() + backup.getStderr()).isZero();
    var mapper = new ObjectMapper();
    var backupResult = mapper.readTree(backup.getStdout());
    assertThat(backupResult.path("registeredReviewSourcesCleared").asInt()).isEqualTo(0);
    assertThat(owner.queryForList("SELECT * FROM app.video ORDER BY id")).isEqualTo(videos);
    assertThat(owner.queryForMap("SELECT * FROM app.review_item WHERE youtube_id='OLDREVIEW99'"))
        .isEqualTo(reviewBefore);
    String bundle = backupResult.path("backup").asText();
    var manifest = postgres.execInContainer("cat", bundle + "/manifest.json");
    assertThat(mapper.readTree(manifest.getStdout()).path("schemaVersion").asInt())
        .isEqualTo(schema == 3 ? 2 : squashed ? 1 : version);
    assertThat(mapper.readTree(manifest.getStdout()).path("schemaGeneration").asText())
        .isEqualTo(squashed ? "squashed-v1" : "");
    var metadata = mapper.readTree(manifest.getStdout());
    var created = java.time.Instant.parse(metadata.path("createdAt").asText());
    var expires = java.time.Instant.parse(metadata.path("expiresAt").asText());
    assertThat(java.time.Duration.between(created, expires))
        .isEqualTo(java.time.Duration.ofDays(7));
    String ledger = "/tmp/withdrawals-v" + schema + ".json";
    var reconcile =
        postgres.execInContainer(
            "python3",
            "-c",
            "import json,os,datetime; os.umask(0o077); t=datetime.datetime.now(datetime.timezone.utc).isoformat(); "
                + "open('"
                + ledger
                + "','w').write(json.dumps({'complete':True,'servicesStoppedAt':t,'verifiedThrough':t,'withdrawnUserIds':['00000000-0000-0000-0000-000000000002']}))");
    assertThat(reconcile.getExitCode()).as(reconcile.getStderr()).isZero();
    var restored =
        postgres.execInContainer(
            "env",
            "PGHOST=127.0.0.1",
            "PGPORT=5432",
            "PGDATABASE=" + target,
            "PGUSER=stelody_migrator",
            "PGPASSWORD=test-migrator",
            "python3",
            "/opt/stelody-backup/database.py",
            "restore",
            "--backup",
            bundle,
            "--target",
            target,
            "--withdrawals",
            ledger);
    assertThat(restored.getExitCode()).as(restored.getStdout() + restored.getStderr()).isZero();
    var result = mapper.readTree(restored.getStdout());
    assertThat(result.path("withdrawalsReconciled").asInt()).isEqualTo(1);
    assertThat(result.path("readyForPublicTraffic").asBoolean()).isFalse();
    if (squashed) {
      if (schema != 3) {
        var aligned =
            postgres.execInContainer(
                "env",
                "PGHOST=127.0.0.1",
                "PGDATABASE=" + target,
                "PGUSER=stelody_migrator",
                "PGPASSWORD=test-migrator",
                "python3",
                "/opt/rebaseline/refresh_initial_schema.py",
                "--database=" + target,
                "--runtime-role=stelody_app",
                "--apply",
                "--services-stopped",
                "--backup-reference=isolated-restored-backup",
                "--history-backup=/tmp/" + target + "-initial-history.json");
        assertThat(aligned.getExitCode()).as(aligned.getStdout() + aligned.getStderr()).isZero();
      }
      assertThat(
              jdbc(target, "stelody_migrator", "test-migrator")
                  .queryForObject(
                      "SELECT has_function_privilege('stelody_collector','app.publish_member_cover(uuid,timestamptz,jsonb,text,text,boolean,uuid,boolean)','EXECUTE')",
                      Boolean.class))
          .isTrue();
      var restoredFlyway =
          Flyway.configure()
              .dataSource(
                  "jdbc:postgresql://"
                      + postgres.getHost()
                      + ":"
                      + postgres.getMappedPort(5432)
                      + "/"
                      + target,
                  "stelody_migrator",
                  "test-migrator")
              .schemas("app", "session")
              .defaultSchema("app")
              .placeholders(Map.of("runtimeRole", "stelody_app"))
              .target(schema == 3 ? "2" : "1")
              .load();
      restoredFlyway.validate();
      assertThat(restoredFlyway.migrate().migrationsExecuted).isZero();
    }
    var restoredReview =
        jdbc(target, "stelody_migrator", "test-migrator")
            .queryForMap("SELECT * FROM app.review_item WHERE youtube_id='OLDREVIEW99'");
    for (String cache :
        new String[] {
          "source_title", "source_published_at", "source_thumbnail_url", "source_duration_seconds"
        }) {
      assertThat(restoredReview.remove(cache)).isNull();
      reviewBefore.remove(cache);
    }
    assertThat(restoredReview).isEqualTo(reviewBefore);
    var dumpText =
        postgres.execInContainer("grep", "-c", "REVIEW_CACHE_SECRET", bundle + "/database.dump");
    assertThat(dumpText.getExitCode()).isEqualTo(1);
    assertThat(
            jdbc(target, "stelody_migrator", "test-migrator")
                .queryForObject(
                    "SELECT count(*) FROM app.admin_audit WHERE review_id='00000000-0000-0000-0000-000000000099' AND after_note='durable decision'",
                    Integer.class))
        .isEqualTo(1);
    if (schema == 1) {
      admin.execute("CREATE DATABASE backup_legacy_roundtrip OWNER stelody_migrator");
      admin.execute("CREATE DATABASE backup_failed_restore OWNER stelody_migrator");
      var compatibility =
          postgres.execInContainer(
              "env",
              "PGHOST=127.0.0.1",
              "PGPORT=5432",
              "PGDATABASE=" + target,
              "PGUSER=stelody_migrator",
              "PGPASSWORD=test-migrator",
              "python3",
              "-c",
              """
          import os,sys,json,subprocess,shutil
          from pathlib import Path
          from datetime import timedelta
          sys.path.insert(0,'/opt/stelody-backup')
          import database
          os.umask(0o077)
          root=Path('/tmp/legacy-compatible');root.mkdir(mode=0o700)
          dump=root/'database.dump'
          subprocess.run(['pg_dump','--format=custom','--no-owner','--schema=app','--schema=session','--extension=pg_trgm','--file='+str(dump)]+['--exclude-table-data='+t for t in database.excluded_data(1,'squashed-v1')],check=True,capture_output=True)
          created=database.now()
          manifest={'format':1,'schemaVersion':1,'schemaGeneration':'squashed-v1','schemaOwner':'stelody_migrator','sourceDatabase':os.environ['PGDATABASE'],'createdAt':created.isoformat(),'expiresAt':(created+timedelta(days=6)).isoformat(),'sha256':database.digest(dump),'excludedData':list(database.excluded_data(1,'squashed-v1'))}
          (root/'manifest.json').write_text(json.dumps(manifest))
          ledger=Path('/tmp/legacy-reconciliation.json');stamp=database.now().isoformat()
          ledger.write_text(json.dumps({'complete':True,'servicesStoppedAt':stamp,'verifiedThrough':stamp,'withdrawnUserIds':[]}))
          os.environ['PGDATABASE']='backup_legacy_roundtrip'
          database.restore(root,'backup_legacy_roundtrip',ledger)
          assert database.sql("SELECT count(*) FROM app.admin_audit WHERE after_note='durable decision'")=='1'
          broken=Path('/tmp/broken-sql-bundle');shutil.copytree(sys.argv[1],broken)
          with (broken/'database.dump').open('a') as f:f.write('SELECT 1/0;')
          metadata=json.loads((broken/'manifest.json').read_text());metadata['sha256']=database.digest(broken/'database.dump');(broken/'manifest.json').write_text(json.dumps(metadata))
          os.environ['PGDATABASE']='backup_failed_restore'
          try:
              database.restore(broken,'backup_failed_restore',ledger)
          except database.OperationError:
              assert database.sql("SELECT count(*) FROM pg_namespace WHERE nspname IN ('app','session')")=='0'
          else:
              raise AssertionError('Invalid SQL restore unexpectedly committed')
          """,
              bundle);
      assertThat(compatibility.getExitCode())
          .as(compatibility.getStdout() + compatibility.getStderr())
          .isZero();
    }
    var runtime = jdbc(target, "stelody_app", "test-runtime");
    if (version >= 35) {
      assertThat(
              runtime.queryForObject(
                  "SELECT public_id FROM app.playlist WHERE name='keep list'", String.class))
          .isEqualTo(publicId);
      runtime.update(
          "INSERT INTO app.playlist(id,user_id,name,created_at,updated_at) VALUES(gen_random_uuid(),'00000000-0000-0000-0000-000000000001','restored default',now(),now())");
      assertThat(
              runtime.queryForObject(
                  "SELECT public_id FROM app.playlist WHERE name='restored default'", String.class))
          .matches("[A-Za-z0-9]{10}")
          .isNotEqualTo(publicId);
      runtime.update("DELETE FROM app.playlist WHERE name='restored default'");
    }
    if (version >= 30) {
      assertThat(
              runtime.queryForObject(
                  "SELECT count(*) FROM app.youtube_public_schedule", Long.class))
          .isZero();
    }
    if (version >= 29) {
      assertThat(
              runtime.queryForObject("SELECT count(*) FROM app.view_milestone_state", Long.class))
          .isZero();
      assertThat(
              runtime.queryForObject("SELECT count(*) FROM app.view_milestone_event", Long.class))
          .isZero();
    }
    if (version >= 28) {
      assertThat(
              runtime.queryForObject(
                  "SELECT artist_id FROM app.artist_registration_request WHERE id='00000000-0000-0000-0000-000000000011'",
                  java.util.UUID.class))
          .isEqualTo(java.util.UUID.fromString("00000000-0000-0000-0000-000000000010"));
      assertThat(
              runtime.queryForObject(
                  "SELECT name FROM app.artist WHERE id='00000000-0000-0000-0000-000000000010'",
                  String.class))
          .isEqualTo("kept artist");
      assertThat(
              runtime.queryForObject(
                  "SELECT error_code FROM app.artist_registration_request WHERE id='00000000-0000-0000-0000-000000000012'",
                  String.class))
          .isEqualTo("ARTIST_REGISTRATION_INTERRUPTED");
      assertThat(
              runtime.queryForObject(
                  "SELECT status FROM app.artist_registration_request WHERE id='00000000-0000-0000-0000-000000000013' AND artist_id IS NULL AND finished_at IS NULL",
                  String.class))
          .isEqualTo("EXPIRED");
      assertThat(
              runtime.queryForObject(
                  "SELECT count(*) FROM app.artist_registration_request WHERE id='00000000-0000-0000-0000-000000000014' AND actor_id IS NULL",
                  Integer.class))
          .isEqualTo(1);
      assertThat(
              runtime.queryForObject(
                  "SELECT has_column_privilege(current_user,'app.artist_registration_request','status','UPDATE')",
                  Boolean.class))
          .isTrue();
      for (String column : new String[] {"id", "actor_id", "body_hash", "created_at", "expires_at"})
        assertThat(
                runtime.queryForObject(
                    "SELECT has_column_privilege(current_user,'app.artist_registration_request',?,'UPDATE')",
                    Boolean.class,
                    column))
            .isFalse();
      assertThat(
              runtime.queryForObject(
                  "SELECT has_table_privilege(current_user,'app.artist_registration_request','DELETE')",
                  Boolean.class))
          .isFalse();
      for (String role : new String[] {"stelody_operator", "stelody_collector"})
        assertThat(
                runtime.queryForObject(
                    "SELECT has_table_privilege(?,'app.artist_registration_request','SELECT')",
                    Boolean.class,
                    role))
            .isFalse();
    }
    if (version >= 26) {
      assertThat(
              runtime.queryForObject("SELECT count(*) FROM app.withdrawal_result", Integer.class))
          .isZero();
      assertThat(
              runtime.queryForObject(
                  "SELECT has_table_privilege(current_user,'app.withdrawal_result','SELECT,INSERT,UPDATE,DELETE')",
                  Boolean.class))
          .isTrue();
      for (String role : new String[] {"stelody_collector", "stelody_operator"})
        assertThat(
                runtime.queryForObject(
                    "SELECT has_table_privilege(?,'app.withdrawal_result','SELECT')",
                    Boolean.class,
                    role))
            .isFalse();
    }
    if (version >= 25) {
      assertThat(runtime.queryForObject("SELECT count(*) FROM app.persistent_login", Integer.class))
          .isZero();
      assertThat(
              runtime.queryForObject(
                  "SELECT has_table_privilege(current_user,'app.persistent_login','SELECT,INSERT,UPDATE,DELETE')",
                  Boolean.class))
          .isTrue();
      assertThat(
              runtime.queryForObject(
                  "SELECT has_table_privilege('stelody_collector','app.persistent_login','SELECT')",
                  Boolean.class))
          .isFalse();
      assertThat(
              runtime.queryForObject(
                  "SELECT has_table_privilege('stelody_operator','app.persistent_login','SELECT')",
                  Boolean.class))
          .isFalse();
    }
    if (version >= 24) {
      assertThat(
              runtime.queryForObject(
                  "SELECT count(*) FROM information_schema.columns WHERE table_schema='app' AND table_name='youtube_authorization' AND column_name IN ('return_path','callback_client','callback_uri')",
                  Integer.class))
          .isEqualTo(3);
      assertThat(
              runtime.queryForObject(
                  "SELECT count(*) FROM app.youtube_authorization", Integer.class))
          .isZero();
      assertThat(
              runtime.queryForObject(
                  "SELECT has_table_privilege(current_user,'app.youtube_authorization','INSERT,UPDATE,DELETE')",
                  Boolean.class))
          .isTrue();
    }
    if (version >= 23)
      assertThat(
              runtime.queryForObject(
                  "SELECT count(*) FROM pg_indexes WHERE schemaname='app' AND (indexname LIKE '%_compact_trgm_idx' OR indexname='song_search_compact_title_idx')",
                  Integer.class))
          .isEqualTo(9);

    if (version >= 27) {
      assertThat(
              runtime.queryForObject(
                  "SELECT registered_batch_hash FROM app.review_item WHERE registered_batch_id='00000000-0000-0000-0000-000000000009'",
                  String.class))
          .isEqualTo("c".repeat(64));
      assertThat(
              runtime.queryForObject(
                  "SELECT count(*) FROM app.review_item WHERE id='00000000-0000-0000-0000-000000000008' AND source_title IS NULL AND source_published_at IS NULL AND source_thumbnail_url IS NULL AND source_duration_seconds IS NULL AND review_status='REGISTERED' AND registered_video_id='00000000-0000-0000-0000-000000000007' AND review_note='keep registration' AND version=3",
                  Integer.class))
          .isEqualTo(1);
      assertThat(
              runtime.queryForObject(
                  "SELECT count(*) FROM information_schema.columns WHERE table_schema='app' AND table_name='review_item' AND column_name IN ('registered_batch_id','registered_batch_hash')",
                  Integer.class))
          .isEqualTo(2);
      assertThat(
              runtime.queryForObject(
                  "SELECT has_function_privilege(current_user,'app.complete_review_candidates(jsonb,jsonb,uuid,text,uuid)','EXECUTE')",
                  Boolean.class))
          .isTrue();
      assertThat(
              runtime.queryForObject(
                  "SELECT has_table_privilege(current_user,'app.review_item','DELETE')",
                  Boolean.class))
          .isFalse();
    }
    if (schema == 3) {
      assertThat(
              runtime.queryForObject(
                  "SELECT calls FROM app.search_visibility_budget", Integer.class))
          .isEqualTo(7);
      assertThat(
              runtime.queryForObject(
                  "SELECT consecutive_misses FROM app.search_visibility_check", Integer.class))
          .isEqualTo(2);
      runtime.execute("UPDATE app.search_visibility_budget SET calls=calls+1");
    }
    assertThat(runtime.queryForList("SELECT * FROM app.member ORDER BY id")).isEqualTo(profiles);
    assertThat(runtime.queryForList("SELECT * FROM app.channel ORDER BY id")).isEqualTo(channels);
    for (String table :
        new String[] {
          "app.app_user", "app.favorite", "app.playlist", "app.playlist_item", "app.song_member"
        })
      assertThat(runtime.queryForObject("SELECT count(*) FROM " + table, Integer.class))
          .as(table)
          .isEqualTo(1);
    for (String table : new String[] {"session.spring_session", "app.youtube_connection"})
      assertThat(runtime.queryForObject("SELECT count(*) FROM " + table, Integer.class))
          .as(table)
          .isZero();
    assertThat(
            runtime.queryForObject(
                "SELECT has_table_privilege(current_user,'app.member','SELECT')", Boolean.class))
        .isTrue();
    assertThat(
            runtime.queryForObject(
                "SELECT has_table_privilege(current_user,'app.member','TRUNCATE')", Boolean.class))
        .isFalse();
  }
}
