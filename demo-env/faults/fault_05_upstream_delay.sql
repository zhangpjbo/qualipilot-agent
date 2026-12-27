-- =============================================================================
-- 故障注入脚本 05：上游用户维表同步超时延迟导致 DWD 关联维度全为空
-- =============================================================================

UPDATE demo_dw.dwd_order_detail
SET user_level = NULL
WHERE biz_date = CURRENT_DATE;

INSERT INTO dq_job_execution (job_name, job_type, target_table, status, rows_read, rows_written, error_log, started_at, finished_at)
VALUES (
  'sync_crm_user_to_ods', 'SYNC', 'demo_dw.ods_user_raw', 'FAILED', 0, 0,
  'ERROR [TimeoutException] Upstream CRM MySQL read timed out after 1800s. Partition ' || CURRENT_DATE || ' not ready before downstream etl_dwd_order_detail started.',
  NOW() - INTERVAL '3 hours', NOW() - INTERVAL '2 hours 30 minutes'
);
