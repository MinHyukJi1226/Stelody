package com.stelody.searchcheck;

import com.stelody.catalog.repository.PublicCatalogSql;
import com.stelody.collector.domain.CollectionBudget;
import com.stelody.collector.domain.CollectionFailure;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.*;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

public final class SearchCheckService {
  private static final ZoneId QUOTA_ZONE = ZoneId.of("America/Los_Angeles");
  private final DataSource source;
  private final SearchProbe probe;
  private final Clock clock;
  private final int dailyLimit;
  private final int missesRequired;
  private final Duration interval;

  public SearchCheckService(
      DataSource source,
      SearchProbe probe,
      Clock clock,
      int dailyLimit,
      int missesRequired,
      Duration interval) {
    if (dailyLimit < 0
        || missesRequired < 2
        || missesRequired > 10
        || interval.compareTo(Duration.ofHours(1)) < 0)
      throw new IllegalArgumentException("SEARCH_CHECK_CONFIGURATION_INVALID");
    this.source = source;
    this.probe = probe;
    this.clock = clock;
    this.dailyLimit = dailyLimit;
    this.missesRequired = missesRequired;
    this.interval = interval;
  }

  record Target(
      UUID song, UUID video, String youtube, String query, String originalTitle, long version) {
    List<String> queries() {
      return Stream.of(query, originalTitle)
          .filter(q -> q != null && !q.isBlank())
          .map(String::strip)
          .distinct()
          .toList();
    }

    String signature() {
      String value =
          queries().stream()
              .map(q -> q.length() + ":" + q)
              .collect(java.util.stream.Collectors.joining());
      try {
        return HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
      } catch (NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  static long lockKey(UUID song) {
    return 73152841062019L ^ song.getMostSignificantBits() ^ song.getLeastSignificantBits();
  }

  public int check(UUID song) throws SQLException {
    try (var connection = source.getConnection()) {
      var jdbc = JdbcClient.create(new SingleConnectionDataSource(connection, true));
      if (!jdbc.sql("SELECT pg_try_advisory_lock(:key)")
          .param("key", lockKey(song))
          .query(Boolean.class)
          .single()) return 0;
      try {
        return run(connection, jdbc, song);
      } finally {
        jdbc.sql("SELECT pg_advisory_unlock(:key)")
            .param("key", lockKey(song))
            .query(Boolean.class)
            .single();
      }
    }
  }

  private int run(Connection connection, JdbcClient jdbc, UUID song) throws SQLException {
    var targets =
        jdbc.sql(
                PublicCatalogSql.SONGS
                    + """
        SELECT s.id, s.representative_video_id, s.youtube_id, s.version,
          COALESCE(NULLIF(btrim(v.source_title),''),s.title) AS original_title,
          COALESCE(NULLIF(btrim(s.recommended_search_query), ''),
            LEFT(COALESCE((SELECT CASE WHEN count(*) >= 3 THEN '스텔라이브'
              ELSE string_agg(m.name, ' ' ORDER BY sm.position,m.id) END FROM app.song_member sm
              JOIN app.member m ON m.id=sm.member_id WHERE sm.song_id=s.id AND sm.confirmed), '') || ' ' || s.title,300)) AS query
        FROM public_songs s JOIN app.video v ON v.id=s.representative_video_id LEFT JOIN app.search_visibility_check c ON c.song_id=s.id
        WHERE s.id=:song AND (c.attempted_at IS NULL OR c.attempted_at <= :due)
        """)
            .param("due", ts(clock.instant().minus(interval)))
            .param("song", song)
            .query(
                (r, n) ->
                    new Target(
                        r.getObject("id", UUID.class),
                        r.getObject("representative_video_id", UUID.class),
                        r.getString("youtube_id"),
                        r.getString("query"),
                        r.getString("original_title"),
                        r.getLong("version")))
            .list();
    int checked = 0;
    var budget = new CollectionBudget(Duration.ofSeconds(45));
    for (var t : targets) {
      budget.remaining();
      try {
        boolean found = false;
        for (String query : t.queries()) {
          budget.remaining();
          if (!reserve(connection, jdbc, t)) return checked;
          if (probe.found(query, t.youtube(), budget)) {
            found = true;
            break;
          }
        }
        save(connection, jdbc, t, found);
        checked++;
      } catch (CollectionFailure failure) {
        // Failed attempts consume quota, but never count as misses or refresh public checkedAt.
        jdbc.sql("UPDATE app.search_visibility_check SET error_code=:code WHERE song_id=:song")
            .param("code", failure.code())
            .param("song", t.song())
            .update();
        if (failure.code().equals("QUOTA_EXHAUSTED")) {
          jdbc.sql("UPDATE app.search_visibility_budget SET exhausted=true WHERE singleton")
              .update();
          break;
        }
        if (failure.code().equals("TIME_LIMIT")) break;
      }
    }
    return checked;
  }

  private boolean reserve(Connection connection, JdbcClient jdbc, Target t) throws SQLException {
    connection.setAutoCommit(false);
    try {
      var day = clock.instant().atZone(QUOTA_ZONE).toLocalDate();
      jdbc.sql(
              "INSERT INTO app.search_visibility_budget(singleton,quota_day) VALUES(true,:day) ON CONFLICT DO NOTHING")
          .param("day", day)
          .update();
      jdbc.sql(
              "UPDATE app.search_visibility_budget SET quota_day=:day,calls=0,exhausted=false WHERE singleton AND quota_day < :day")
          .param("day", day)
          .update();
      int reserved =
          jdbc.sql(
                  "UPDATE app.search_visibility_budget SET calls=calls+1 WHERE singleton AND quota_day=:day AND (:limit=0 OR calls < :limit) AND NOT exhausted")
              .param("day", day)
              .param("limit", dailyLimit)
              .update();
      if (reserved == 0) {
        connection.rollback();
        return false;
      }
      jdbc.sql(
              """
          INSERT INTO app.search_visibility_check(song_id,video_id,query_hash,song_version,attempted_at)
          VALUES(:song,:video,:query,:version,:now)
          ON CONFLICT(song_id) DO UPDATE SET attempted_at=excluded.attempted_at,
            video_id=excluded.video_id,query_hash=excluded.query_hash,song_version=excluded.song_version,
            consecutive_misses=CASE WHEN search_visibility_check.video_id=excluded.video_id
              AND search_visibility_check.query_hash=excluded.query_hash AND search_visibility_check.song_version=excluded.song_version
              THEN search_visibility_check.consecutive_misses ELSE 0 END
          """)
          .param("song", t.song())
          .param("video", t.video())
          .param("query", t.signature())
          .param("version", t.version())
          .param("now", ts(clock.instant()))
          .update();
      connection.commit();
      return true;
    } catch (RuntimeException | SQLException e) {
      connection.rollback();
      throw e;
    } finally {
      connection.setAutoCommit(true);
    }
  }

  private void save(Connection connection, JdbcClient jdbc, Target t, boolean found)
      throws SQLException {
    connection.setAutoCommit(false);
    try {
      // Lock/revalidate after HTTP: never overwrite an administrator edit, hidden song or changed
      // video.
      var valid =
          jdbc.sql(
                  PublicCatalogSql.SONGS
                      + """
          SELECT s.id FROM app.song_entry s JOIN public_songs p ON p.id=s.id
          WHERE s.id=:song AND s.representative_video_id=:video AND s.version=:version FOR UPDATE OF s
          """)
              .param("song", t.song())
              .param("video", t.video())
              .param("version", t.version())
              .query(UUID.class)
              .optional();
      if (valid.isEmpty()) {
        connection.rollback();
        return;
      }
      int misses =
          jdbc.sql(
                  """
          UPDATE app.search_visibility_check SET consecutive_misses=CASE WHEN :found THEN 0 ELSE LEAST(consecutive_misses+1,:threshold) END,
            succeeded_at=:now,error_code=NULL WHERE song_id=:song RETURNING consecutive_misses
          """)
              .param("found", found)
              .param("threshold", missesRequired)
              .param("now", ts(clock.instant()))
              .param("song", t.song())
              .query(Integer.class)
              .single();
      String status = found ? "NORMAL" : misses >= missesRequired ? "DIFFICULT" : null;
      jdbc.sql(
              """
          UPDATE app.song_entry SET search_visibility=COALESCE(:status,search_visibility),
            recommended_search_query=CASE WHEN :status='DIFFICULT'
              THEN COALESCE(NULLIF(btrim(recommended_search_query),''),:query)
              ELSE recommended_search_query END,
            search_checked_at=:now,version=version+1 WHERE id=:song
          """)
          .param("status", status, java.sql.Types.VARCHAR)
          .param("query", t.query())
          .param("now", ts(clock.instant()))
          .param("song", t.song())
          .update();
      jdbc.sql("UPDATE app.search_visibility_check SET song_version=:version WHERE song_id=:song")
          .param("version", t.version() + 1)
          .param("song", t.song())
          .update();
      connection.commit();
    } catch (RuntimeException | SQLException e) {
      connection.rollback();
      throw e;
    } finally {
      connection.setAutoCommit(true);
    }
  }

  private static Timestamp ts(Instant value) {
    return Timestamp.from(value);
  }
}
