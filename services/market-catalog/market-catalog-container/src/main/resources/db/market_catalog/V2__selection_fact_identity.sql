-- RB-7 (ADR-024 D3): one fact per (aggregate, type, version). Until now every SelectionDefined fact of a market shared
-- the market's tuple and differed only by subject. A new one has the selection as its own aggregate. Facts are history:
-- none is rewritten, so the earlier rows stay outside the index and outside the validation of the constraint. They are
-- never to be relayed, and they can no longer be updated; a consumer starts from a snapshot of this service.
CREATE UNIQUE INDEX outbox_event_natural_key ON outbox_event (aggregate_id, event_type, aggregate_version)
    WHERE NOT (event_type = 'SelectionDefined' AND aggregate_type = 'Market');

ALTER TABLE outbox_event ADD CONSTRAINT selection_fact_has_own_aggregate
    CHECK (event_type <> 'SelectionDefined' OR aggregate_type = 'MarketSelection') NOT VALID;
