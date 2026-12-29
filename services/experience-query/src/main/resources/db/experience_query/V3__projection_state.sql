-- S35: the generation of the view and whether it may be read. A rebuild empties the view, so its rows may be deleted.
CREATE TABLE projection_state (
    singleton  boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    generation bigint  NOT NULL,
    phase      text    NOT NULL CHECK (phase IN ('REBUILDING', 'ACTIVE'))
);
INSERT INTO projection_state (generation, phase) VALUES (1, 'ACTIVE');

GRANT SELECT, UPDATE (generation, phase) ON projection_state TO experience_query_app;
GRANT DELETE ON board, board_authority, offer, distrusted_event TO experience_query_app;
GRANT SELECT ON projection_state TO experience_query_backup, experience_query_ro;
