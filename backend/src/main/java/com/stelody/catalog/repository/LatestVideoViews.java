package com.stelody.catalog.repository;

import com.stelody.song.dto.SongDtos;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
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
    if (extra.isPresent() && (publishedAt == null || extra.get().at().isAfter(publishedAt)))
      return extra.get();
    return new Value(publishedCount, publishedAt);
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
