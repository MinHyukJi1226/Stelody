package com.stelody.catalog.repository;

import com.stelody.song.dto.SongDtos;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Latest actual observation for detail displays; never changes ranking publications. */
@Repository
public class LatestVideoViews {
  public record Value(Long count, Instant at) {}

  private final JdbcClient jdbc;

  public LatestVideoViews(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Value resolve(UUID video, Long publishedCount, Instant publishedAt, Instant now) {
    var extra =
        jdbc.sql(
                """
        SELECT view_count,observed_at FROM app.view_milestone_state
        WHERE video_id=:video AND available AND observed_at<=:now AND observed_at>=:oldest
        """)
            .param("video", video)
            .param("now", Timestamp.from(now))
            .param("oldest", Timestamp.from(now.minusSeconds(30L * 86400)))
            .query((r, n) -> new Value(r.getLong(1), r.getTimestamp(2).toInstant()))
            .optional();
    return newer(publishedCount, publishedAt, extra.orElse(null));
  }

  public List<SongDtos.Video> videos(List<SongDtos.Video> videos, Instant now) {
    if (videos.isEmpty()) return videos;
    var extra =
        jdbc
            .sql(
                """
        SELECT video_id,view_count,observed_at FROM app.view_milestone_state
        WHERE video_id IN (:videos) AND available AND observed_at<=:now AND observed_at>=:oldest
        """)
            .param("videos", videos.stream().map(SongDtos.Video::id).toList())
            .param("now", Timestamp.from(now))
            .param("oldest", Timestamp.from(now.minusSeconds(30L * 86400)))
            .query(
                (r, n) ->
                    java.util.Map.entry(
                        r.getObject(1, UUID.class),
                        new Value(r.getLong(2), r.getTimestamp(3).toInstant())))
            .list()
            .stream()
            .collect(Collectors.toMap(java.util.Map.Entry::getKey, java.util.Map.Entry::getValue));
    return videos.stream()
        .map(
            video -> {
              var value = newer(video.viewCount(), video.viewsObservedAt(), extra.get(video.id()));
              return new SongDtos.Video(
                  video.id(),
                  video.youtubeId(),
                  video.kind(),
                  video.url(),
                  video.embeddable(),
                  video.videoVersion(),
                  video.publishedAt(),
                  value.count(),
                  value.at());
            })
        .toList();
  }

  private Value newer(Long count, Instant at, Value extra) {
    return extra != null && (at == null || extra.at().isAfter(at)) ? extra : new Value(count, at);
  }

  public SongDtos.Card card(SongDtos.Card card, UUID video, Instant now) {
    var value = resolve(video, card.viewCount(), card.viewsObservedAt(), now);
    return new SongDtos.Card(
        card.id(),
        card.title(),
        card.type(),
        card.publishedAt(),
        card.thumbnailUrl(),
        card.participants(),
        card.work(),
        card.multipleParticipants(),
        card.isSpecialEvent(),
        card.specialEventLabel(),
        value.count(),
        value.at(),
        card.youtubeId(),
        card.videoVersion(),
        card.threeDYoutubeId());
  }
}
