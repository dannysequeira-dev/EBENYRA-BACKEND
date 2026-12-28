-- S13: the history by period, when no market narrows it.
CREATE INDEX trading_instruction_received ON trading_instruction (tenant_id, book_id, received_at);
