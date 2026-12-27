-- =============================================================================
-- 故障注入脚本 03：补数重跑脚本未幂等导致 DWD 表主键 order_id 重复
-- =============================================================================

INSERT INTO demo_dw.dwd_order_detail (order_id, user_id, buyer_mobile, user_level, channel, order_status, pay_amount, biz_date)
SELECT order_id, user_id, buyer_mobile, user_level, channel, order_status, pay_amount, biz_date
FROM demo_dw.dwd_order_detail
WHERE biz_date = CURRENT_DATE
LIMIT 40;

INSERT INTO dq_job_execution (job_name, job_type, target_table, status, rows_read, rows_written, error_log, started_at, finished_at)
VALUES (
  'etl_dwd_order_detail_backfill', 'SQL_ETL', 'demo_dw.dwd_order_detail', 'SUCCESS', 40, 40,
  'INFO Manual backfill rerun executed without DELETE partition / ON CONFLICT deduplication for biz_date=' || CURRENT_DATE,
  NOW() - INTERVAL '40 minutes', NOW() - INTERVAL '39 minutes'
);
