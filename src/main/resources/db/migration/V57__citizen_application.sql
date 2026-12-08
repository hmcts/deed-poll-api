-- A citizen's draft application (plan 20261202-citizen-2a-api-drafts, decision 3): their own table, never
-- deedpoll_deedpoll, whose state is date-derived and which feeds caseworker lists, MI, CCD and the Gazette.
-- Owned by the citizen's IDAM uid; kept until expires_at, which each save moves (never past created_at + 90 days).
-- deed_poll_id is for a later submission; application deletion clears it.
create table deedpoll_citizen_application (
    id uuid primary key,
    owner_uid text not null check (length(owner_uid) between 1 and 255),
    answers jsonb not null default '{}'::jsonb,
    progress jsonb not null default '[]'::jsonb,
    citizenship jsonb,
    revision integer not null default 1 check (revision > 0),
    save_count integer not null default 1 check (save_count > 0),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    expires_at timestamptz not null,
    deed_poll_id uuid
);
create index deedpoll_citizen_application_owner_idx on deedpoll_citizen_application (owner_uid);
create index deedpoll_citizen_application_expires_idx on deedpoll_citizen_application (expires_at);
