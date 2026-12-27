-- =============================================================================
-- 故障注入脚本 01：同步字段超长截断导致下游 GMV 暴跌 38%
-- 使用方式：在 QualiPilot 启动并注册 demo 数据源后执行，然后触发 RCA 排查
-- =============================================================================

-- 1. 登记模拟血缘关系（假设 datasource_id = 1）
INSERT INTO dq_lineage_edge (datasource_id, upstream_table, downstream_table, transform_sql, job_name)
VALUES
  (1, 'demo_dw.ods_order_raw', 'demo_dw.dwd_order_detail', 'INSERT INTO demo_dw.dwd_order_detail SELECT ... FROM demo_dw.ods_order_raw LEFT JOIN demo_dw.ods_user_raw', 'etl_dwd_order_detail'),
  (1, 'demo_dw.ods_user_raw', 'demo_dw.dwd_order_detail', 'INSERT INTO demo_dw.dwd_order_detail SELECT ... FROM demo_dw.ods_order_raw LEFT JOIN demo_dw.ods_user_raw', 'etl_dwd_order_detail'),
  (1, 'demo_dw.dwd_order_detail', 'demo_dw.ads_daily_gmv', 'INSERT INTO demo_dw.ads_daily_gmv SELECT biz_date, COUNT(*), SUM(pay_amount) FROM demo_dw.dwd_order_detail GROUP BY biz_date', 'etl_ads_daily_gmv')
ON CONFLICT DO NOTHING;

-- 2. 删除今日 MINI_APP 渠道订单模拟同步丢数，并重算今日 GMV
DELETE FROM demo_dw.dwd_order_detail WHERE biz_date = CURRENT_DATE AND channel = 'MINI_APP';
UPDATE demo_dw.ads_daily_gmv
SET order_cnt = (SELECT COUNT(*) FROM demo_dw.dwd_order_detail WHERE biz_date = CURRENT_DATE AND order_status = 'PAID'),
    gmv_amount = (SELECT COALESCE(SUM(pay_amount), 0) FROM demo_dw.dwd_order_detail WHERE biz_date = CURRENT_DATE AND order_status = 'PAID')
WHERE biz_date = CURRENT_DATE;

-- 3. 写入上游同步任务报错日志（SeaTunnel/DataX 风格真实错误栈）
INSERT INTO dq_job_execution (job_name, job_type, target_table, status, rows_read, rows_written, error_log, started_at, finished_at)
VALUES (
  'sync_mysql_order_to_ods', 'SYNC', 'demo_dw.ods_order_raw', 'PARTIAL_SUCCESS', 260, 162,
  'ERROR [SeaTunnel-Writer] Batch write failed for channel=MINI_APP_V4_PROMOTION_2026: ERROR: value too long for type character varying(16). Skipped 98 records in dirty-data sink.',
  NOW() - INTERVAL '2 hours', NOW() - INTERVAL '1 hour 55 minutes'
);
