-- Existing registrations stay unchanged; only administrative registrations may omit the representative.
ALTER TABLE award_registrations
    ADD COLUMN admin_created_by UUID,
    ALTER COLUMN representative_user_id DROP NOT NULL,
    ALTER COLUMN representative_cpf_encrypted DROP NOT NULL;

-- Preserve the creating administrator UUID for audit, independently of account deletion.
ALTER TABLE award_registrations ADD CONSTRAINT ck_award_registration_origin
    CHECK ((admin_created_by IS NULL AND representative_user_id IS NOT NULL AND representative_cpf_encrypted IS NOT NULL)
        OR (admin_created_by IS NOT NULL AND representative_user_id IS NULL AND representative_cpf_encrypted IS NULL));
