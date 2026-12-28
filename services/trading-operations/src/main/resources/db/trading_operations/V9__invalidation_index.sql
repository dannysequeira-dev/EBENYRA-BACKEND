-- The invalidation relay looks only at its own kind of fact, however long the history of the outbox grows.
CREATE INDEX outbox_event_invalidating ON outbox_event (sequence) WHERE event_type IN ('TradingSuspensionChanged');
