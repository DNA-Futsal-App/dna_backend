ALTER TABLE award_registration_entries ADD COLUMN administrative_media_revalidated_at TIMESTAMPTZ;

CREATE TABLE award_admin_media_replacements (
    id UUID PRIMARY KEY,
    edition_id UUID NOT NULL,
    registration_id UUID NOT NULL,
    entry_id UUID NOT NULL,
    admin_user_id UUID NOT NULL,
    entry_version BIGINT NOT NULL,
    reason VARCHAR(500) NOT NULL,
    raw_object VARCHAR(700) NOT NULL,
    par_id VARCHAR(500) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING','PROCESSING','APPLIED','FAILED')),
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    deleted_votes BIGINT NOT NULL DEFAULT 0,
    paused BOOLEAN NOT NULL DEFAULT FALSE,
    message VARCHAR(500)
);
CREATE INDEX idx_award_admin_media_replacements_status ON award_admin_media_replacements(status, expires_at);
CREATE TABLE award_admin_media_edit_audit (
    id UUID PRIMARY KEY,
    edition_id UUID NOT NULL,
    registration_id UUID NOT NULL,
    entry_id UUID NOT NULL,
    admin_user_id UUID NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL,
    reason VARCHAR(500) NOT NULL,
    old_source VARCHAR(20) NOT NULL,
    new_source VARCHAR(20) NOT NULL,
    old_link VARCHAR(2000),
    new_link VARCHAR(2000),
    old_object VARCHAR(700),
    new_object VARCHAR(700),
    old_approved_at TIMESTAMPTZ,
    new_approved_at TIMESTAMPTZ NOT NULL,
    deleted_votes BIGINT NOT NULL CHECK (deleted_votes >= 0),
    paused BOOLEAN NOT NULL
);
CREATE INDEX idx_award_admin_media_edit_audit_entry ON award_admin_media_edit_audit(entry_id, changed_at);
