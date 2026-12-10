-- Four Gazette spreadsheets per batch (adult/minor x referred/not referred), each password protected.
-- Additive only, with no UPDATE of any row: the deletion fence's deferred trigger refuses an UPDATE of a fenced case.
-- The legacy kinds 'adult' and 'minor' stay valid for batches sent before this change.

alter table deedpoll_gazette_request_case drop constraint deedpoll_gazette_request_case_kind_check;
alter table deedpoll_gazette_request_case alter column kind type varchar(24);
alter table deedpoll_gazette_request_case add constraint deedpoll_gazette_request_case_kind_check
    check (kind in ('adult', 'minor', 'adult-referred', 'adult-not-referred', 'minor-referred', 'minor-not-referred'));

alter table deedpoll_gazette_request_file drop constraint deedpoll_gazette_request_file_kind_check;
alter table deedpoll_gazette_request_file_content drop constraint deedpoll_gazette_request_file_content_kind_check;
alter table deedpoll_gazette_request_file_content
    drop constraint deedpoll_gazette_request_file_content_batch_id_kind_fkey;

alter table deedpoll_gazette_request_file alter column kind type varchar(24);
alter table deedpoll_gazette_request_file_content alter column kind type varchar(24);

alter table deedpoll_gazette_request_file add constraint deedpoll_gazette_request_file_kind_check
    check (kind in ('adult', 'minor', 'adult-referred', 'adult-not-referred', 'minor-referred', 'minor-not-referred'));
alter table deedpoll_gazette_request_file_content add constraint deedpoll_gazette_request_file_content_kind_check
    check (kind in ('adult', 'minor', 'adult-referred', 'adult-not-referred', 'minor-referred', 'minor-not-referred'));
alter table deedpoll_gazette_request_file_content
    add constraint deedpoll_gazette_request_file_content_batch_id_kind_fkey
    foreign key (batch_id, kind) references deedpoll_gazette_request_file (batch_id, kind);

-- The batch's one password, stored with every file row so a resend can read it back. A new-format file can never be
-- stored without it; only the two legacy kinds may be passwordless.
alter table deedpoll_gazette_request_file_content add column file_password varchar(64);
alter table deedpoll_gazette_request_file_content add constraint deedpoll_gazette_request_file_content_password_check
    check (kind in ('adult', 'minor') or file_password is not null);
