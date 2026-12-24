-- RB-7 (ADR-024 D3): one fact per (aggregate, type, version). Forward only. No row is deleted or rewritten: facts
-- written before this migration keep their random identifiers. A database that already holds two facts with one key
-- refuses the constraint, and the migration fails as a whole for a person to examine.
ALTER TABLE outbox_event
    ADD CONSTRAINT outbox_event_natural_key UNIQUE (aggregate_id, event_type, aggregate_version);
