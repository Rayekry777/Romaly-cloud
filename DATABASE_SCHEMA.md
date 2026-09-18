# Roamly Cloud 数据库结构与服务归属

结构基线为单体 ray-server/src/main/resources/schema-init.sql。本工程使用各服务独立 Flyway 迁移；当前没有已执行迁移。

updatedAt: 2026-09-18
baselineBusinessTables: 51
migrationStrategy: independent-database-per-service
physicalForeignKeys: false
businessId: Long internally, string over HTTP
money: integer cents
rate: basis points

## 全局规则

- 每张业务表只由一个服务写入；跨服务关系通过业务 ID、内部接口和领域事件维护。
- 不声明跨库物理外键。服务数据库账号没有其他服务库的读写权限。
- 订单、支付、退款、券、账本、核销、结算和审计保留追加式事实与版本控制。
- 单体 schema-init.sql 仅作结构比对输入，禁止在新工程或虚拟机直接运行。

## 服务数据库和表归属

| 数据库 | 服务 | 可写业务表 |
|---|---|---|
| roamly_identity | identity | user、user_profile、admin_user |
| roamly_merchant | merchant | merchant_account、merchant_application、merchant_staff_invitation、city、district、shop、shop_type、shop_review、shop_review_media |
| roamly_platform | platform | media_asset、business_media_asset、operation_audit_log |
| roamly_content | content | content_section、section_follow、post、post_media、post_like、post_comment、post_comment_like、follow |
| roamly_product | product | voucher_product、voucher_package_item、voucher_product_detail、voucher_product_tag、voucher_product_cash_rule、voucher_product_discount_rule、voucher_product_multi_use_rule |
| roamly_trade | trade | voucher_order、user_voucher、user_voucher_qr_code、voucher_redemption |
| roamly_finance | finance | payment_transaction、voucher_refund、voucher_refund_item、voucher_refund_attempt、commission_rule、fund_ledger_entry、settlement_batch、settlement_item、settlement_attempt |
| roamly_support | support | customer_service_ticket、customer_service_message、customer_service_attachment、customer_service_read_cursor、customer_service_tag、customer_service_ticket_tag、customer_service_transfer、customer_service_quick_reply |
| roamly_discovery | discovery | shop_discovery_projection、product_discovery_projection、discovery_projection_checkpoint |

## 逻辑关系与访问边界

| 关系 | 权威服务 | 其他服务获得方式 |
|---|---|---|
| 用户与资料 | identity | 内部受控用户摘要 |
| 商户、门店、地域与分类 | merchant | 门店状态与范围内部查询；事件投影 |
| 商品、规则、库存与补贴 | product | 可购快照、库存命令、商品事件 |
| 订单、券、二维码、核销 | trade | 订单与券上下文、资格校验、状态命令 |
| 支付、退款、账本和结算 | finance | 资金上下文、退款结算命令、状态事件 |
| 媒体、审计和实时连接 | platform | 文件授权、审计与刷新事件 |
| 内容互动 | content | 内容事件与受控摘要 |
| 客服上下文 | support | identity、merchant、trade、finance 的最小查询接口 |

## 每服务技术表

| 表 | 用途 | 关键约束 |
|---|---|---|
| undo_log | Seata AT 回滚 | Seata 管理 |
| event_outbox | 全局提交后可靠发布事件 | event_id 唯一；状态、重试、聚合版本索引 |
| event_consumption | 消息消费去重 | event_id 与 consumer_name 唯一 |
| command_deduplication | 内部命令幂等 | caller_service、命令类型、幂等键唯一 |

## 演进状态

| 阶段 | 数据演进 | 状态 |
|---|---|---|
| 1 | 完成单体 51 表归属；未创建任何服务数据库 | 已实现 |
| 3 | 确定 Flyway、Seata 兼容与技术表迁移模板 | 未实现 |
| 8-19 | 按服务创建 V1 结构、索引和开发种子 | 未实现 |
| 21 | 结构、索引、逻辑关系和资金不变量全量对齐 | 未实现 |

## 逐表字段与索引证据

[字段和索引基线](docs/baseline/schema.json)由单体 SQL 自动提取，覆盖全部 51 表。主键、唯一索引和字段声明均保留原定义；不代表微服务数据库已经创建。逻辑关系与演示数据参见[原始结构说明](docs/baseline/数据库表结构与开发数据说明.md)。
