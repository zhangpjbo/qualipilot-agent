-- =============================================================================
-- QualiPilot-Agent 模拟三层数仓环境 (ODS -> DWD -> ADS)
-- 启动 docker compose up -d 后自动执行，开箱即用无需 Hadoop/Spark 集群
-- =============================================================================

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'vector') THEN
        EXECUTE 'CREATE EXTENSION IF NOT EXISTS vector';
    END IF;
END
$$;
CREATE SCHEMA IF NOT EXISTS demo_dw;

-- 1. ODS 原始订单表（含模拟 PII 手机号字段，用于验证脱敏护栏）
CREATE TABLE IF NOT EXISTS demo_dw.ods_order_raw (
    order_id       VARCHAR(32)    NOT NULL,
    user_id        BIGINT,
    buyer_mobile   VARCHAR(20),
    channel        VARCHAR(32)    NOT NULL,
    order_status   VARCHAR(32)    NOT NULL,
    pay_amount     NUMERIC(12, 2) NOT NULL,
    biz_date       DATE           NOT NULL,
    created_at     TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);
COMMENT ON TABLE demo_dw.ods_order_raw IS 'ODS 层原始交易订单同步表';
COMMENT ON COLUMN demo_dw.ods_order_raw.order_id IS '交易订单唯一号';
COMMENT ON COLUMN demo_dw.ods_order_raw.user_id IS '下单用户ID';
COMMENT ON COLUMN demo_dw.ods_order_raw.buyer_mobile IS '买家手机号（敏感PII）';
COMMENT ON COLUMN demo_dw.ods_order_raw.channel IS '下单渠道：APP_V2 / APP_V3 / WEB / MINI_APP';
COMMENT ON COLUMN demo_dw.ods_order_raw.order_status IS '订单状态码：PAID / REFUNDED / CANCELLED';
COMMENT ON COLUMN demo_dw.ods_order_raw.pay_amount IS '实付金额（元，必须大于0）';

-- 2. ODS 原始用户维表
CREATE TABLE IF NOT EXISTS demo_dw.ods_user_raw (
    user_id        BIGINT         PRIMARY KEY,
    real_name      VARCHAR(64),
    id_card        VARCHAR(32),
    user_level     VARCHAR(16)    NOT NULL,
    biz_date       DATE           NOT NULL
);
COMMENT ON TABLE demo_dw.ods_user_raw IS 'ODS 层用户主数据同步表';

-- 3. DWD 交易订单明细宽表
CREATE TABLE IF NOT EXISTS demo_dw.dwd_order_detail (
    order_id       VARCHAR(32)    NOT NULL,
    user_id        BIGINT,
    buyer_mobile   VARCHAR(20),
    user_level     VARCHAR(16),
    channel        VARCHAR(32)    NOT NULL,
    order_status   VARCHAR(32)    NOT NULL,
    pay_amount     NUMERIC(12, 2) NOT NULL,
    biz_date       DATE           NOT NULL,
    etl_time       TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);
COMMENT ON TABLE demo_dw.dwd_order_detail IS 'DWD 层交易订单明细宽表（关联用户等级）';

-- 4. ADS 每日 GMV 汇总表
CREATE TABLE IF NOT EXISTS demo_dw.ads_daily_gmv (
    biz_date       DATE           PRIMARY KEY,
    order_cnt      BIGINT         NOT NULL,
    gmv_amount     NUMERIC(16, 2) NOT NULL,
    etl_time       TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);
COMMENT ON TABLE demo_dw.ads_daily_gmv IS 'ADS 层每日 GMV 经营指标汇总表';

-- 初始化正常基线数据（200 条正常用户 + 1000 条近 5 日正常订单）
INSERT INTO demo_dw.ods_user_raw (user_id, real_name, id_card, user_level, biz_date)
SELECT g,
       '测试用户' || g,
       '11010119900101' || LPAD(g::text, 4, '0'),
       CASE WHEN g % 5 = 0 THEN 'VIP' WHEN g % 2 = 0 THEN 'GOLD' ELSE 'NORMAL' END,
       CURRENT_DATE
FROM generate_series(1, 200) AS g
ON CONFLICT DO NOTHING;

INSERT INTO demo_dw.ods_order_raw (order_id, user_id, buyer_mobile, channel, order_status, pay_amount, biz_date, created_at)
SELECT 'ORD-' || TO_CHAR(CURRENT_DATE - (g % 5), 'YYYYMMDD') || '-' || LPAD(g::text, 5, '0'),
       ((g - 1) % 200) + 1,
       '138' || LPAD((10000000 + g)::text, 8, '0'),
       CASE g % 4 WHEN 0 THEN 'APP_V2' WHEN 1 THEN 'APP_V3' WHEN 2 THEN 'WEB' ELSE 'MINI_APP' END,
       CASE g % 10 WHEN 0 THEN 'REFUNDED' WHEN 1 THEN 'CANCELLED' ELSE 'PAID' END,
       ROUND((50 + (g % 500) * 1.35)::numeric, 2),
       CURRENT_DATE - (g % 5),
       NOW() - ((g % 5) * INTERVAL '1 day')
FROM generate_series(1, 1000) AS g;

INSERT INTO demo_dw.dwd_order_detail (order_id, user_id, buyer_mobile, user_level, channel, order_status, pay_amount, biz_date)
SELECT o.order_id, o.user_id, o.buyer_mobile, u.user_level, o.channel, o.order_status, o.pay_amount, o.biz_date
FROM demo_dw.ods_order_raw o
LEFT JOIN demo_dw.ods_user_raw u ON o.user_id = u.user_id;

INSERT INTO demo_dw.ads_daily_gmv (biz_date, order_cnt, gmv_amount)
SELECT biz_date, COUNT(*), SUM(pay_amount)
FROM demo_dw.dwd_order_detail
WHERE order_status = 'PAID'
GROUP BY biz_date
ON CONFLICT (biz_date) DO UPDATE SET order_cnt = EXCLUDED.order_cnt, gmv_amount = EXCLUDED.gmv_amount;
