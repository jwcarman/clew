-- The outbox of shipments, for H2 and PostgreSQL. It creates only what is missing.
CREATE TABLE IF NOT EXISTS order_outbox (
  outbox_position BIGINT                   NOT NULL PRIMARY KEY,
  order_id        VARCHAR(64)              NOT NULL,
  customer_id     VARCHAR(64)              NOT NULL,
  shipped_at      TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX IF NOT EXISTS order_outbox_customer ON order_outbox (customer_id, outbox_position);
-- One row: the last position given out (see OrderOutbox).
CREATE TABLE IF NOT EXISTS order_outbox_position (last_position BIGINT NOT NULL);
INSERT INTO order_outbox_position (last_position)
SELECT 0 WHERE NOT EXISTS (SELECT 1 FROM order_outbox_position);
