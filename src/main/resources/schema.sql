CREATE TABLE IF NOT EXISTS coupons (
    id                 BIGINT PRIMARY KEY,
    remaining_quantity INT NOT NULL
);

-- 1-0 단계: 문제를 직접 보려고 UNIQUE(coupon_id, user_id) 를 일부러 걸지 않았다
CREATE TABLE IF NOT EXISTS coupon_issuances (
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    coupon_id BIGINT NOT NULL,
    user_id   BIGINT NOT NULL,
    -- 100개 소진까지 걸린 시간을 재는 용도
    issued_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
