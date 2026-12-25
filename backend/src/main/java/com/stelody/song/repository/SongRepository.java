package com.stelody.song.repository;

import com.stelody.catalog.repository.PublicCatalogSql;
import com.stelody.song.domain.SongCursor.Position;
import com.stelody.song.domain.SongQuery;
import com.stelody.song.domain.SongRecommendations.Candidate;
import com.stelody.song.dto.SongDtos;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SongRepository {
  public record Row(
      UUID id,
      String title,
      String type,
      UUID workId,
      UUID videoId,
      String youtubeId,
      String videoKind,
      Instant publishedAt,
      String thumbnailUrl,
      boolean embeddable,
      boolean multipleParticipants,
      boolean specialEvent,
      String specialEventLabel,
      Long viewCount,
      Instant observedAt,
      String searchVisibility,
      String recommendedQuery,
      Instant checkedAt,
      int rank,
      boolean threeD,
      String threeDYoutubeId) {}

  private final JdbcClient jdbc;

  public SongRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public UUID publication() {
    return jdbc.sql(SongSqlQueries.PUBLICATION)
        .query((rs, n) -> new Publication(rs.getObject(1, UUID.class)))
        .single()
        .id();
  }

  private record Publication(UUID id) {}

  public List<Integer> years() {
    return jdbc.sql(SongSqlQueries.YEARS).query(Integer.class).list();
  }

  public List<Candidate> recommendationCandidates() {
    var members = new LinkedHashMap<UUID, List<UUID>>();
    jdbc.sql(SongSqlQueries.RECOMMENDATION_CANDIDATES)
        .query(
            (rs, n) -> {
              members
                  .computeIfAbsent(rs.getObject("id", UUID.class), key -> new ArrayList<>())
                  .add(rs.getObject("member_id", UUID.class));
              return 0;
            })
        .list();
    return members.entrySet().stream()
        .map(entry -> new Candidate(entry.getKey(), List.copyOf(entry.getValue())))
        .toList();
  }

  public List<Row> list(SongQuery query, UUID publication, Position cursor) {
    var statement = SongSqlQueries.list(query, publication, cursor);
    return jdbc.sql(statement.sql()).params(statement.parameters()).query(this::map).list();
  }

  public List<Row> groupSongs(
      SongQuery query, UUID publication, Position cursor, String groupBy, String groupId) {
    var statement = SongSqlQueries.list(query, publication, cursor, groupBy, groupId);
    return jdbc.sql(statement.sql()).params(statement.parameters()).query(this::map).list();
  }

  public long groupCount(SongQuery query, UUID publication, String groupBy, String groupId) {
    var statement = SongSqlQueries.count(query, publication, groupBy, groupId);
    return jdbc.sql(statement.sql()).params(statement.parameters()).query(Long.class).single();
  }

  public long count(SongQuery query, UUID publication) {
    var statement = SongSqlQueries.count(query, publication);
    return jdbc.sql(statement.sql()).params(statement.parameters()).query(Long.class).single();
  }

  public Optional<Row> find(UUID id, UUID publication) {
    var statement = SongSqlQueries.find(id, publication);
    return jdbc.sql(statement.sql()).params(statement.parameters()).query(this::map).optional();
  }

  public Optional<UUID> findIdByYoutubeId(String youtubeId) {
    return jdbc.sql("SELECT song_id FROM app.video WHERE youtube_id = :youtubeId")
        .param("youtubeId", youtubeId)
        .query(UUID.class)
        .optional();
  }

  public List<Row> findAll(List<UUID> ids, UUID publication) {
    if (ids.isEmpty()) return List.of();
    var statement = SongSqlQueries.findAll(ids, publication);
    return jdbc.sql(statement.sql()).params(statement.parameters()).query(this::map).list();
  }

  public List<Row> related(Row song, UUID publication) {
    if (song.workId() == null) return List.of();
    var statement = SongSqlQueries.related(song.id(), song.workId(), publication);
    return jdbc.sql(statement.sql()).params(statement.parameters()).query(this::map).list();
  }

  // Batch the relationships once per page, rather than one query per card.
  public List<SongDtos.Card> cards(List<Row> rows) {
    if (rows.isEmpty()) return List.of();
    var ids = rows.stream().map(Row::id).toList();
    var participants = loadParticipants(ids);
    var workIds =
        rows.stream().map(Row::workId).filter(java.util.Objects::nonNull).distinct().toList();
    var works = loadWorks(workIds);
    return rows.stream()
        .map(
            row ->
                new SongDtos.Card(
                    row.id(),
                    row.title(),
                    row.type(),
                    row.publishedAt(),
                    row.thumbnailUrl(),
                    List.copyOf(participants.getOrDefault(row.id(), List.of())),
                    works.get(row.workId()),
                    row.multipleParticipants(),
                    row.specialEvent(),
                    row.specialEventLabel(),
                    row.viewCount(),
                    row.observedAt(),
                    row.youtubeId(),
                    row.threeD() ? "3D" : "STANDARD",
                    row.threeDYoutubeId()))
        .toList();
  }

  private Map<UUID, List<SongDtos.Participant>> loadParticipants(List<UUID> ids) {
    var participants = new HashMap<UUID, List<SongDtos.Participant>>();
    jdbc.sql(SongSqlQueries.PARTICIPANTS)
        .param("ids", ids)
        .query(
            (rs, n) -> {
              participants
                  .computeIfAbsent(rs.getObject("song_id", UUID.class), k -> new ArrayList<>())
                  .add(
                      new SongDtos.Participant(
                          rs.getObject("id", UUID.class),
                          rs.getString("name"),
                          rs.getString("kind"),
                          rs.getString("activity_status")));
              return 0;
            })
        .list();
    return participants;
  }

  private Map<UUID, SongDtos.Work> loadWorks(List<UUID> workIds) {
    var works = new HashMap<UUID, SongDtos.Work>();
    if (!workIds.isEmpty())
      jdbc.sql(SongSqlQueries.WORKS)
          .param("ids", workIds)
          .query(
              (rs, n) -> {
                var work =
                    works.computeIfAbsent(
                        rs.getObject("id", UUID.class),
                        id -> {
                          try {
                            return new SongDtos.Work(id, rs.getString("title"), new ArrayList<>());
                          } catch (SQLException exception) {
                            throw new IllegalStateException(exception);
                          }
                        });
                UUID artistId = rs.getObject("artist_id", UUID.class);
                if (artistId != null)
                  work.artists().add(new SongDtos.Artist(artistId, rs.getString("artist_name")));
                return 0;
              })
          .list();
    return works;
  }

  public List<SongDtos.ExternalLink> links(UUID songId, UUID workId) {
    return jdbc.sql(
            "SELECT platform,url FROM app.external_link WHERE "
                + (songId != null ? "song_id" : "work_id")
                + "=:id ORDER BY platform,id")
        .param("id", songId != null ? songId : workId)
        .query(SongDtos.ExternalLink.class)
        .list();
  }

  public List<SongDtos.Karaoke> karaoke(UUID songId, UUID workId) {
    var stored =
        jdbc.sql(
                "SELECT provider,status,number FROM app.karaoke_entry WHERE "
                    + (songId != null ? "song_id" : "work_id")
                    + "=:id ORDER BY provider")
            .param("id", songId != null ? songId : workId)
            .query(SongDtos.Karaoke.class)
            .list();
    var result = new ArrayList<SongDtos.Karaoke>();
    for (String provider : List.of("TJ", "KY"))
      result.add(
          stored.stream()
              .filter(k -> provider.equals(k.provider()))
              .findFirst()
              .orElse(new SongDtos.Karaoke(provider, "UNKNOWN", null)));
    return result;
  }

  public List<SongDtos.Video> videos(UUID songId, UUID publication, Instant now) {
    return jdbc.sql(
            """
        SELECT v.id,v.youtube_id,v.video_kind,v.embeddable,v.source_title ~* %s AS is_three_d,
          COALESCE(v.published_at,v.source_published_at) AS published_at,p.view_count,p.observed_at
        FROM app.video v
        LEFT JOIN app.published_video_view p ON p.video_id=v.id AND p.publication_id=:publication
          AND p.observed_at>=:oldest AND p.observed_at<=:now
        WHERE v.song_id=:songId AND v.availability='PUBLIC'
          AND COALESCE(v.published_at,v.source_published_at) IS NOT NULL
        ORDER BY is_three_d, COALESCE(v.published_at,v.source_published_at) DESC,v.id
        """
                .formatted(com.stelody.catalog.repository.PublicCatalogSql.THREE_D_TITLE))
        .param("songId", songId)
        .param("publication", publication)
        .param("oldest", Timestamp.from(now.minusSeconds(30L * 86400)))
        .param("now", Timestamp.from(now))
        .query(
            (rs, n) ->
                new SongDtos.Video(
                    rs.getObject("id", UUID.class),
                    rs.getString("youtube_id"),
                    rs.getString("video_kind"),
                    "https://www.youtube.com/watch?v=" + rs.getString("youtube_id"),
                    rs.getBoolean("embeddable"),
                    rs.getBoolean("is_three_d") ? "3D" : "STANDARD",
                    instant(rs, "published_at"),
                    rs.getObject("view_count", Long.class),
                    instant(rs, "observed_at")))
        .list();
  }

  public record VideoIdentity(UUID id, String youtubeId) {}

  public Optional<VideoIdentity> findVideo(UUID songId, String youtubeId) {
    return jdbc.sql(
            PublicCatalogSql.VIDEOS
                + "SELECT id,youtube_id FROM public_videos WHERE song_id=:song AND youtube_id=:youtube")
        .param("song", songId)
        .param("youtube", youtubeId)
        .query((r, n) -> new VideoIdentity(r.getObject(1, UUID.class), r.getString(2)))
        .optional();
  }

  private Row map(ResultSet rs, int n) throws SQLException {
    return new Row(
        rs.getObject("id", UUID.class),
        rs.getString("title"),
        rs.getString("song_type"),
        rs.getObject("work_id", UUID.class),
        rs.getObject("representative_video_id", UUID.class),
        rs.getString("youtube_id"),
        rs.getString("video_kind"),
        instant(rs, "published_at"),
        rs.getString("thumbnail_url"),
        rs.getBoolean("embeddable"),
        rs.getLong("participant_count") > 1,
        rs.getBoolean("is_special_event"),
        rs.getString("special_event_label"),
        rs.getObject("view_count", Long.class),
        instant(rs, "observed_at"),
        rs.getString("search_visibility"),
        rs.getString("recommended_search_query"),
        instant(rs, "search_checked_at"),
        rs.getInt("search_rank"),
        rs.getBoolean("is_three_d"),
        rs.getString("three_d_youtube_id"));
  }

  private Instant instant(ResultSet rs, String column) throws SQLException {
    var value = rs.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }
}
