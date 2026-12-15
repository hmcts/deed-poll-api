-- The prepared Gazette spreadsheets, kept with the batch's send record so a Sent batch can be resent with the
-- same files (ADR-0013). Written in the transaction that commits send authority; deleted after expires_at.
create table deedpoll_gazette_request_file_content (
    batch_id uuid not null references deedpoll_gazette_request(id),
    kind varchar(5) not null check (kind in ('adult', 'minor')),
    content bytea not null,
    sha256 varchar(64) not null check (sha256 ~ '^[0-9a-f]{64}$'),
    expires_at timestamp not null,
    primary key (batch_id, kind),
    foreign key (batch_id, kind) references deedpoll_gazette_request_file(batch_id, kind),
    check (encode(sha256(content), 'hex') = sha256)
);

create index deedpoll_gazette_request_file_content_expires_idx
    on deedpoll_gazette_request_file_content (expires_at);
