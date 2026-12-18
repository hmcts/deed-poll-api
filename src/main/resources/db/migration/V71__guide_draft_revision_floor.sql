-- Plan 20261218-guidance-editing review: a draft recreated after a discard or publish must not reuse a revision an
-- earlier draft of the same guide held, or a stale save, discard, publish or restore could pass the clash check against
-- the replacement. draft_floor is the highest revision any earlier draft of the guide reached (-1: none); the next draft
-- starts at draft_floor + 1, so a guide's first draft is still revision 0.
alter table deedpoll_guide add column draft_floor integer not null default -1 check (draft_floor >= -1);
