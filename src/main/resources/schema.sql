CREATE TABLE IF NOT EXISTS coupons (
    id                 BIGINT PRIMARY KEY,
    remaining_quantity INT NOT NULL
);

CREATE TABLE IF NOT EXISTS coupon_issuances (
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    coupon_id BIGINT NOT NULL,
    user_id   BIGINT NOT NULL,
    -- 100개 소진까지 걸린 시간을 재는 용도
    issued_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 같은 사용자가 같은 쿠폰을 두 번 받지 못하게 하는 마지막 방어선.
-- 테이블이 이미 있는 DB 에도 적용되도록 CREATE TABLE 안이 아니라 따로 둔다
CREATE UNIQUE INDEX IF NOT EXISTS uk_coupon_issuances_coupon_user
    ON coupon_issuances (coupon_id, user_id);
