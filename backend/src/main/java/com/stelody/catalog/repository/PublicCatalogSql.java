package com.stelody.catalog.repository;

public final class PublicCatalogSql {
  private PublicCatalogSql() {}

  public static final String THREE_D_TITLE =
      "'(^|[^[:alnum:]])(4K|3D[[:space:]]+(LIVE|COVER))([^[:alnum:]]|$)'";

  // Shared by cards, details, related songs, member counts and member song lists.
  public static final String SONGS =
      """
      WITH public_songs AS (
        SELECT s.*, v.youtube_id, v.video_kind, COALESCE(v.published_at, v.source_published_at) AS published_at,
          COALESCE(v.thumbnail_url, v.source_thumbnail_url) AS thumbnail_url, v.embeddable,
          (v.source_title ~* %1$s) AS is_three_d,
          (SELECT alt.youtube_id FROM app.video alt
           WHERE alt.song_id = s.id AND alt.availability = 'PUBLIC'
             AND COALESCE(alt.published_at, alt.source_published_at) IS NOT NULL
             AND alt.source_title ~* %1$s
           ORDER BY (alt.id = v.id) DESC, COALESCE(alt.published_at, alt.source_published_at) DESC, alt.id
           LIMIT 1) AS three_d_youtube_id,
          (SELECT count(*) FROM app.song_member sm WHERE sm.song_id = s.id AND sm.confirmed)
          + (SELECT count(*) FROM app.song_external_artist ea WHERE ea.song_id = s.id AND ea.confirmed)
            AS participant_count
        FROM app.song_entry s JOIN app.video v ON v.id = s.representative_video_id AND v.song_id = s.id
        WHERE s.visibility = 'PUBLISHED' AND v.availability = 'PUBLIC' AND COALESCE(v.published_at, v.source_published_at) IS NOT NULL
          AND EXISTS (SELECT 1 FROM app.song_member sm WHERE sm.song_id = s.id AND sm.confirmed)
      )
      """
          .formatted(THREE_D_TITLE);

  // Each connected public video keeps its own observations and milestone history.
  public static final String VIDEOS =
      SONGS
          + """
      , public_videos AS (
        SELECT v.* FROM public_songs s JOIN app.video v ON v.song_id=s.id
        WHERE v.availability='PUBLIC' AND COALESCE(v.published_at,v.source_published_at) IS NOT NULL
      )
      """;
}
