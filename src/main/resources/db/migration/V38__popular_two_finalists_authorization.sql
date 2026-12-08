-- Existing and future regular disputes retain the three/four-finalist policy.
-- Only an explicit administrative resume may authorize a reduced roster.
ALTER TABLE award_popular_context_windows
    ADD COLUMN two_finalists_authorized BOOLEAN NOT NULL DEFAULT FALSE;
