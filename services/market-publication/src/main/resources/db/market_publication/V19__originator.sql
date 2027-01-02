-- S14: the person behind a change that came with a delegated context (Spec 012). Nullable: a change of a workload
-- names no person. Additive; the previous image keeps writing these rows.
ALTER TABLE event_board_change
    ADD COLUMN originator_kind text,
    ADD COLUMN originator_ref  text,
    ADD COLUMN decision_id     uuid,
    ADD COLUMN grant_version   bigint;

ALTER TABLE offer_change
    ADD COLUMN originator_kind text,
    ADD COLUMN originator_ref  text,
    ADD COLUMN decision_id     uuid,
    ADD COLUMN grant_version   bigint;

-- Written by nobody yet: S13 states the person of a publication from T506 on.
ALTER TABLE publication
    ADD COLUMN originator_kind text,
    ADD COLUMN originator_ref  text,
    ADD COLUMN decision_id     uuid,
    ADD COLUMN grant_version   bigint;
