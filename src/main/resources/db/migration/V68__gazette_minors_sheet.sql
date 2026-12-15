-- Three Gazette spreadsheets per new batch: adults not referred, adults referred, and every minor in one 'minors'
-- sheet. Additive only, with no UPDATE of any row: the deletion fence's deferred trigger refuses an UPDATE of a fenced
-- case. The legacy kinds and the four-sheet kinds stay valid, so every batch already sent can still be read and resent
-- as it was sent. 'minors' fits V60's varchar(24).

alter table deedpoll_gazette_request_case drop constraint deedpoll_gazette_request_case_kind_check;
alter table deedpoll_gazette_request_case add constraint deedpoll_gazette_request_case_kind_check
    check (kind in ('adult', 'minor', 'adult-referred', 'adult-not-referred', 'minor-referred', 'minor-not-referred',
                    'minors'));

alter table deedpoll_gazette_request_file drop constraint deedpoll_gazette_request_file_kind_check;
alter table deedpoll_gazette_request_file add constraint deedpoll_gazette_request_file_kind_check
    check (kind in ('adult', 'minor', 'adult-referred', 'adult-not-referred', 'minor-referred', 'minor-not-referred',
                    'minors'));

alter table deedpoll_gazette_request_file_content drop constraint deedpoll_gazette_request_file_content_kind_check;
alter table deedpoll_gazette_request_file_content add constraint deedpoll_gazette_request_file_content_kind_check
    check (kind in ('adult', 'minor', 'adult-referred', 'adult-not-referred', 'minor-referred', 'minor-not-referred',
                    'minors'));
