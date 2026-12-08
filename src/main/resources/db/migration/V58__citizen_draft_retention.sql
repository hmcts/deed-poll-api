-- How long a citizen's draft application is kept after its last save (plan 20261202-citizen-2a-api-drafts,
-- decision 6): a Delivery Manager process setting, 1 to 90 days, seeded 30 (Steve, 2026-12-01). A draft's expires_at
-- is stored at each save from the setting as it is then, so a change applies to drafts saved afterwards only.
ALTER TABLE deedpoll_process_settings
    ADD COLUMN draft_retention_days integer NOT NULL DEFAULT 30
        CONSTRAINT deedpoll_process_settings_draft_retention_days_check CHECK (draft_retention_days BETWEEN 1 AND 90);
