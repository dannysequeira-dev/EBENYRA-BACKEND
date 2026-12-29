-- S35: how long the ticker remembers its keys, what it already offers, and that its entries are never changed.
ALTER TABLE ticker_taken ADD COLUMN recorded_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE ticker_origin ADD COLUMN recorded_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE ticker_awaiting ADD COLUMN recorded_at timestamptz NOT NULL DEFAULT now();

INSERT INTO ticker_published (tenant_id, book_id, profile_id, market_id, content)
SELECT tenant_id, book_id, profile_id, market_id,
    json_build_object('priceVersion', price_version, 'state', state, 'line', line, 'odds', selections)
FROM offer
ON CONFLICT DO NOTHING;

REVOKE UPDATE ON ticker_entry FROM experience_query_app;
