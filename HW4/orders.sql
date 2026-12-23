CREATE TABLE IF NOT EXISTS orders (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    amount INTEGER NOT NULL CHECK (amount > 0),
    description TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('NEW', 'FINISHED', 'CANCELLED'))
);

CREATE INDEX IF NOT EXISTS orders_user_idx ON orders (user_id);
