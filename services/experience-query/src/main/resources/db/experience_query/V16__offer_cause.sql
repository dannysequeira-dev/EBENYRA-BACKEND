-- S35: why an offer is not open, as the publication owner states it. Null for an open offer, and for one told before
-- this column until the view is rebuilt. It tells a withdrawn line from a current one and a trader's hold from the rest.
ALTER TABLE offer ADD COLUMN cause text;
