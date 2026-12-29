-- Receipts of a mapping that follows the provider's main line, which are read apart from those of a fixed line.
ALTER TABLE feed_receipt ADD COLUMN follows_line boolean NOT NULL DEFAULT false;
