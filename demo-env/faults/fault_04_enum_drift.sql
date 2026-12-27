-- =============================================================================
-- 故障注入脚本 04：业务端新增未报备枚举值 PARTIAL_REFUND（Schema/枚举漂移）
-- =============================================================================

UPDATE demo_dw.ods_order_raw
SET order_status = 'PARTIAL_REFUND'
WHERE biz_date = CURRENT_DATE AND channel = 'WEB';

UPDATE demo_dw.dwd_order_detail
SET order_status = 'PARTIAL_REFUND'
WHERE biz_date = CURRENT_DATE AND channel = 'WEB';
