-- A resend of a Sent Gazette batch (ADR-0013): its own record, never a second request row. The batch's own row,
-- reservations, V31 history and every case's date stay as they were. The delivery configuration is frozen at
-- admission, from the settings then current, and the lifecycle invariants are V34's.
create table deedpoll_gazette_resend (
    id uuid primary key,
    batch_id uuid not null references deedpoll_gazette_request(id),
    request_id uuid not null unique,
    payload_hash varchar(64) not null check (payload_hash ~ '^[0-9a-f]{64}$'),
    submitted_by_id varchar(255) not null,
    submitted_by_name varchar(200) not null,
    submitted_at timestamp not null,
    recipient_email varchar(254) not null,
    recipient_revision integer not null check (recipient_revision > 0),
    template_id uuid not null,
    reply_to_id uuid not null,
    retention_weeks integer not null check (retention_weeks between 1 and 78),
    owner uuid not null,
    lease_until timestamp not null,
    state varchar(16) not null check (state in ('Preparing', 'Sending', 'Sent', 'NotSent', 'Uncertain')),
    send_started_at timestamp,
    settled_at timestamp,
    failure_code varchar(40),
    provider_notification_id uuid,
    template_version integer check (template_version > 0),
    check (lease_until > submitted_at),
    check ((state in ('Preparing', 'Sending') and settled_at is null and failure_code is null)
        or (state = 'Sent' and settled_at is not null and failure_code is null
            and provider_notification_id is not null)
        or (state = 'NotSent' and settled_at is not null and failure_code is not null and failure_code in
            ('PREPARATION_FAILED', 'CONFIGURATION_INVALID', 'PROVIDER_REFUSED', 'PRE_SEND_EXPIRED'))
        or (state = 'Uncertain' and settled_at is not null and failure_code is not null
            and failure_code = 'SEND_OUTCOME_UNKNOWN')),
    check ((state = 'Preparing' and send_started_at is null)
        or (state in ('Sending', 'Sent', 'Uncertain') and send_started_at is not null)
        or state = 'NotSent'),
    check (state <> 'NotSent' or ((send_started_at is null and failure_code <> 'PROVIDER_REFUSED')
        or (send_started_at is not null and failure_code = 'PROVIDER_REFUSED')))
);
-- One live resend (Preparing or Sending) per batch.
create unique index deedpoll_gazette_resend_live on deedpoll_gazette_resend (batch_id)
    where state in ('Preparing', 'Sending');
create index deedpoll_gazette_resend_batch on deedpoll_gazette_resend (batch_id, submitted_at desc);
create index deedpoll_gazette_resend_recovery on deedpoll_gazette_resend (lease_until, id)
    where state in ('Preparing', 'Sending');
