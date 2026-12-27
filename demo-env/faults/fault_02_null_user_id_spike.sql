-- =============================================================================
-- 故障注入脚本 02：APP_V3 渠道订单凌晨 2 点后 user_id 大量为空（空值率飙升）
-- =============================================================================

UPDATE demo_dw.ods_order_raw
SET user_id = NULL
WHERE biz_date = CURRENT_DATE AND channel = 'APP_V3';

UPDATE demo_dw.dwd_order_detail
SET user_id = NULL, user_level = NULL
WHERE biz_date = CURRENT_DATE AND channel = 'APP_V3';

INSERT INTO dq_job_execution (job_name, job_type, target_table, status, rows_read, rows_written, error_log, started_at, finished_at)
VALUES (
  'sync_mysql_order_to_ods', 'SYNC', 'demo_dw.ods_order_raw', 'SUCCESS', 200, 200,
  'WARN [SchemaCheck] Source table order_info received 48 rows with NULL user_id from client channel=APP_V3 after 02:00 release.',
  NOW() - INTERVAL '1 hour', NOW() - INTERVAL '58 minutes'
);
