# 企业数据标准与质量规范（示例知识库文档）

## STD-001 交易订单主键唯一性规范
- **适用表/字段**：所有交易域表的 `order_id` 字段。
- **规则要求**：`order_id` 必须全局唯一且不允许为 NULL，重复记录数必须等于 0。
- **校验模板**：`SELECT COUNT(*) - COUNT(DISTINCT order_id) AS metric_value FROM <table>`。
- **告警级别**：CRITICAL。

## STD-002 用户外键完整性规范
- **适用字段**：`user_id`、`buyer_id`、`member_id`。
- **规则要求**：交易明细表（DWD 层）中 `user_id` 空值率必须小于 1%（`<= 0.01`）。
- **告警级别**：HIGH。

## STD-003 金额字段数值合法性规范
- **适用字段**：`pay_amount`、`gmv_amount`、`order_amt`。
- **规则要求**：实付金额与 GMV 必须严格大于 0，负值或 0 值占比必须为 0。
- **校验模板**：`SELECT SUM(CASE WHEN pay_amount <= 0 THEN 1 ELSE 0 END) AS metric_value FROM <table>`。
- **告警级别**：CRITICAL。

## STD-004 订单状态码表枚举规范
- **适用字段**：`order_status`。
- **标准码表**：合法枚举值仅允许 `('PAID', 'REFUNDED', 'CANCELLED')`。
- **规则要求**：非法枚举值条数必须等于 0，业务新增状态前必须先走数据标准评审流程。
- **告警级别**：HIGH。

## STD-005 手机号敏感字段格式与脱敏规范
- **适用字段**：`buyer_mobile`、`phone`、`mobile`。
- **规则要求**：中国大陆手机号必须满足正则 `^1[3-9][0-9]{9}$`，且严禁将明文传输给外部 AI 模型。

## STD-006 核心汇总指标环比波动规范
- **适用表**：所有 ADS 层经营汇总表（如 `ads_daily_gmv`）。
- **规则要求**：当日总行数或 `gmv_amount` 较近 7 日均值下跌超过 30%（`minDropPct: -0.30`）或上涨超过 50% 时必须立即触发波动告警与根因排查。
