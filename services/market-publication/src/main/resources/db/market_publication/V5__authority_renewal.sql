-- S14: authority of a board that is on is renewed while its owner keeps stating it. Renewals are facts of their own,
-- counted here, so that they do not move the board revision that offers are made against.
ALTER TABLE event_board ADD COLUMN renewals bigint NOT NULL DEFAULT 0;
CREATE INDEX event_board_due ON event_board (observed_at)
    WHERE intent = 'ON_BOARD' AND sporting_status IN ('SCHEDULED', 'IN_PROGRESS');
GRANT UPDATE (renewals) ON event_board TO market_publication_app;
