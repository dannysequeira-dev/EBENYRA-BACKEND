-- S13: the order in which states were recorded, so that they can be read in pages.
ALTER TABLE trading_transition ADD COLUMN sequence bigint GENERATED ALWAYS AS IDENTITY;

CREATE UNIQUE INDEX trading_transition_sequence ON trading_transition (sequence);
CREATE INDEX trading_transition_recorded ON trading_transition (recorded_at, sequence);

GRANT SELECT ON SEQUENCE trading_transition_sequence_seq TO trading_operations_backup;
