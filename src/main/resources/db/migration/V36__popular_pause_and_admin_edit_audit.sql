ALTER TABLE award_popular_context_windows ADD COLUMN paused_at TIMESTAMPTZ;

CREATE TABLE award_admin_registration_edit_audit (
    id UUID PRIMARY KEY,
    edition_id UUID NOT NULL,
    registration_id UUID NOT NULL,
    admin_user_id UUID NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL,
    reason VARCHAR(500) NOT NULL,
    previous_name VARCHAR(150) NOT NULL,
    new_name VARCHAR(150) NOT NULL,
    previous_instagram VARCHAR(64) NOT NULL,
    new_instagram VARCHAR(64) NOT NULL,
    previous_team_id VARCHAR(100) NOT NULL,
    new_team_id VARCHAR(100) NOT NULL,
    deleted_votes BIGINT NOT NULL CHECK (deleted_votes >= 0),
    paused_windows INTEGER NOT NULL CHECK (paused_windows >= 0)
);
CREATE INDEX idx_award_admin_registration_edit_audit_registration
    ON award_admin_registration_edit_audit (registration_id, changed_at);
CREATE INDEX idx_award_popular_votes_edition_entry_edit
    ON award_popular_votes (edition_id, entry_id);
