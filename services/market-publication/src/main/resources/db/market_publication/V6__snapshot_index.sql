-- S14: a snapshot page finds the offers of its events without reading every publication of the book.
CREATE INDEX publication_event ON publication (tenant_id, book_id, event_id);
