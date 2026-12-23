CREATE TABLE IF NOT EXISTS accounts (
    user_id TEXT PRIMARY KEY,
    balance INTEGER NOT NULL CHECK (typeof(balance) = 'integer' AND balance >= 0)
);

CREATE TABLE IF NOT EXISTS inbox (
    order_id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    amount INTEGER NOT NULL CHECK (amount > 0),
    processed INTEGER NOT NULL DEFAULT 0 CHECK (processed IN (0, 1))
);

CREATE INDEX IF NOT EXISTS inbox_pending_idx ON inbox (order_id) WHERE processed = 0;
