-- S35: the retention of the ticker's keys runs every cycle.
CREATE INDEX ticker_taken_recorded ON ticker_taken (tenant_id, book_id, recorded_at);
CREATE INDEX ticker_origin_recorded ON ticker_origin (tenant_id, book_id, recorded_at);
CREATE INDEX ticker_awaiting_recorded ON ticker_awaiting (tenant_id, book_id, recorded_at);
