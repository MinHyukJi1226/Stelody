CREATE TABLE app.search_visibility_check (
    song_id uuid PRIMARY KEY REFERENCES app.song_entry(id) ON DELETE CASCADE,
    video_id uuid NOT NULL,
    query_hash varchar(64) NOT NULL,
    song_version bigint NOT NULL,
    consecutive_misses integer NOT NULL DEFAULT 0 CHECK (consecutive_misses >= 0),
    attempted_at timestamptz NOT NULL,
    succeeded_at timestamptz,
    error_code varchar(40)
);
CREATE TABLE app.search_visibility_budget (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    quota_day date NOT NULL,
    calls integer NOT NULL DEFAULT 0 CHECK (calls >= 0),
    exhausted boolean NOT NULL DEFAULT false
);
GRANT SELECT, INSERT, UPDATE ON app.search_visibility_check, app.search_visibility_budget TO "${runtimeRole}";
