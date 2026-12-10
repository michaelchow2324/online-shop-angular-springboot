ALTER TABLE product ADD COLUMN stock_quantity INT NOT NULL DEFAULT 100;

CREATE TABLE processed_events (
  event_id VARCHAR(255) PRIMARY KEY,
  order_id BIGINT NOT NULL,
  processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);