CREATE TABLE orders (
    order_id VARCHAR(64) PRIMARY KEY,
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    status VARCHAR(7) NOT NULL,
    payment_id UUID,
    CHECK ((status = 'PENDING' AND payment_id IS NULL)
        OR (status = 'PAID' AND payment_id IS NOT NULL))
);
