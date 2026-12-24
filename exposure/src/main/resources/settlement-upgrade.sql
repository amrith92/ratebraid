-- Run once, offline, only on pre-settlement books and shards. Stop all old writers first.
ALTER TABLE rb_charge ADD COLUMN actual bigint CHECK (actual >= 0 AND actual <= amount);
UPDATE rb_charge SET actual = amount WHERE EXISTS (
    SELECT 1 FROM rb_request r WHERE r.book_id = rb_charge.book_id
      AND r.request_id = rb_charge.request_id AND r.outcome = 'COMMITTED'
);

CREATE TABLE rb_donation (
    destination integer PRIMARY KEY,
    last_round bigint NOT NULL CHECK (last_round > 0)
);
