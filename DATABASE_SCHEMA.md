# 数据库结构与服务归属

> 2026-12-28 · [助手 V2 候选](docs/ASSISTANT_V2.md)已完成本地定向验证，尚未发布。沿用现有交易、操作审计与评测表，无新增 SQL 迁移。匿名诊断写入环境隔离的 Redis 列表，最多 100 条，一天未写入自动过期。

## AgentScope 评测归档

平台库由 Flyway 执行 `V12__ai_evaluation_report.sql`，先升级 platform，再更新 voice、identity 和 gateway。

`ai_evaluation_report` 以环境和任务 ID 为主键。按操作者和时间查最近报告，按 gate_key 和开始时间核对最新评测结论，按 expires_ms 清理。时间为毫秒，保留 30 天，每小时清理过期项。报告保留检查项、结果与用量，排除原始测试问题、登录票据和密钥。旧应用回退保留此表，不改写已执行的迁移。可恢复比较任务只写当前环境 Redis，无需业务库新表。

[微信登录、助手核验与存储管理](docs/AGENT_STORAGE.md) · 消费者仅使用微信登录。升级已有开发库前请先阅读增量迁移步骤。

## 结构真源与数量

各服务 `src/main/resources/db/migration` 下的有序 Flyway SQL 是结构真源。当前数量按源码迁移统计。identity V5、platform V10、product V3 和 trade V8 为源码版本，既有环境的实际执行状态另行核对。基线与结构机器数据位于 [数据入口](docs/README.md#验证数据)。

九库合计 64 张业务事实表、36 张通用技术表、7 张服务专用技术表和 3 张展示投影，共 110 张非 Flyway 表。每个库另有自己的 `flyway_schema_history`。本文明确区分业务事实和可恢复技术状态，Discovery投影不属于原51张业务表。

| 服务数据库 | 当前迁移 | 业务事实表 | 技术/投影表 | 非Flyway合计 |
|---|---|---:|---:|---:|
| roamly_identity | V5 | 9 | 5 | 14 |
| roamly_merchant | V6 | 9 | 4 | 13 |
| roamly_platform | V10 | 8 | 8 | 16 |
| roamly_content | V3 | 8 | 4 | 12 |
| roamly_product | V3 | 8 | 4 | 12 |
| roamly_trade | V8 | 5 | 5 | 10 |
| roamly_finance | V9 | 9 | 5 | 14 |
| roamly_support | V2 | 8 | 4 | 12 |
| roamly_discovery | V4 | 0 | 7 | 7 |

## 隔离、逻辑关系与初始化

源码中的持久化访问按所属服务归入entity、mapper或repository目录；共享模块不承载业务Entity/Mapper。Java包名调整不改变本页表清单、迁移版本或已执行SQL校验和。

- 每库独立账号，仅所属服务可写；九账号跨库读取均已验证1142拒绝。禁止跨库Join、共享Entity/Mapper或跨库事务SQL。
- 当前表没有物理外键。下述order_id、user_id、shop_id、product_id、media_id等关系由应用与内部接口维护，不代表数据库级外键。
- identity用户关联merchant点评、content动态、trade订单和support申请人；merchant门店关联product商品、trade订单和finance账本；引用方只保存所需ID与历史快照。
- trade订单关联用户券与核销，finance退款项关联券/核销/订单，settlement_item关联finance本库账本。快照不能被当前商品、用户或投影覆盖。
- 通用技术表为undo_log、event_outbox、event_consumption、command_deduplication；后两者的去重不能脱离消费/业务事务单独提交。
- merchant V3包含城市、区县和门店类型参考字典。其他基础账号、服务密钥、任务注册和演示业务数据不由业务V1自动填充，见[部署指南](docs/DEPLOYMENT.md)。
- Seata与XXL-JOB有独立系统库；Nacos、Redis、对象与观测存储不计入九个业务库表数。

## 金额、时间与迁移约束

ID为全局Long，对外字符串；金额以分，费率以基点。订单、券、退款与核销保存业务所需冻结字段。账本只追加；已结算后退款进入后续调整。

退款/结算lease_until由数据库CURRENT_TIMESTAMP(6)生成、比较；其他业务日期按各接口与Asia/Shanghai口径处理，不能把所有无时区时间统一视为UTC。

只追加迁移，禁止编辑已执行SQL或repair掩盖漂移。finance V9规范旧异常租约，不改业务金额与状态；旧Worker不可在新结构上任意回退，应用回滚需事先核对前向兼容性。

## 逐库表摘要

每表列出实际字段名、类型与可空性，以及主键、唯一约束、二级索引和CHECK名称；字段默认值、完整CHECK表达式、生成列和DDL以相应Flyway文件为准。通用表虽同名，仍在九个独立数据库中各自维护。

### identity（V5）

V4 新增四张私有表，初始为空。voice 经签名接口读取必要偏好和提交本人长期表达。消费者会话仍由 identity 校验。identity 通过单独的 `trade.learning.read` 服务权限读取本人近 180 天最多 100 笔独立有效核销的类别及时间，按当前状态排除撤销、退款和取消，未保存订单明细。调用失败仅略过该推测依据。

[V5 对话历史](roamly-identity/src/main/resources/db/migration/V5__agent_conversation_history.sql) 新增两张空表。仅 identity 访问 SQL。voice 按独立的 `identity.history.read`、`identity.history.write` 权限和本人登录凭据调用签名接口。部署时先升级 identity 和服务信任，再切换 voice。两者使用同一助手 Redis 库（开发配置为 DB 0）撤销关联临时会话和未提交确认权限。

#### agent_conversation

当前账号的聊天记录独立于偏好、订单与临时授权。主键 `conversation_id` 为 UUID，`user_id` 归属本人，`create_request_id` 与用户联合唯一。城市和标题存 `city_code`、`title`。每次接收问题或改名推进 `revision`，轮次另以 `active_turn_id` 和 `generation` 隔离迟到回答。时间为 UTC 毫秒，包含 `created_at`、`updated_at`、`expires_at`、`deleted_at`。列表按用户、删除状态、更新时间和 UUID 建索引，过期索引用于批量清理。

#### agent_conversation_message

主键 `message_id` 为 UUID，按 `conversation_id` 逻辑关联本人会话。唯一键分别为 `(conversation_id,turn_id,role)` 与 `(conversation_id,ordinal)`。每轮只写一条问题、一条助手消息。按 `generation`、`last_seq` 与 `status` 校验写入，`content_json` 仅保留清洗后的文字、可回看的公开门店、套餐、笔记与评价引用和筛选条件。时间字段为 `created_at`、`updated_at`。不保存原始语音、精确定位、确认凭证或令牌。

`revision` 用于跨设备续聊、改名和删除的并发校验。它与 Redis 短期会话的 `contextVersion`、事件游标 `seq` 分开维护。恢复对话时只读本人同城历史，不恢复下单授权或可执行卡片。详见[续聊协议](docs/VOICE_ASSISTANT.md#逐店输出与跨设备续聊)。

每次接受新问题重算有效期，`RAY_AGENT_HISTORY_RETENTION_DAYS` 默认 30 天，范围 1 至 365。删除或过期后不可读写，清空消息和标题，保留一天的去重标记。后台每分钟最多清理 50 条过期会话或标记。历史删除不删除偏好和交易。

#### user_agent_settings

仅限当前用户。主键 `user_id` 逻辑关联用户。首次访问默认启用学习，记忆版本从 0 开始。事务先锁定设置行，校验客户端读取的 `memory_version`，再更新偏好和版本。清空、暂停、恢复时推进 `cleared_at`，拒收该毫秒及以前的历史依据。暂停期间保留本人设置和明确表达，不采集新行为。

#### user_agent_preference

主键为 `user_id,preference_key`。按白名单存本人设置或本人长期表达的值、来源、版本和更新时间。单项删除将值清空并以 `forget_before` 阻止历史回填。推测项读取时计算，不保存成确定事实。清空删除偏好行，保留购物和收藏记录。

#### user_agent_signal

主键为 `user_id,source,event_id`，按用户、特征和发生时间索引，另有过期索引。主动浏览按会话编号去重，收藏按门店去重，表达只记去重标识。浏览证据有效 30 天、收藏 90 天、表达去重 1 天，过期后不计入推荐，下次记录时回收本人过期行。删除偏好清除特征，保留短期防重放标识。不保存音频、原始对话、精确坐标、券码或支付信息。

#### user_shop_favorite

主键为 `user_id,shop_id`。两字段逻辑关联用户和门店，按用户、收藏时间索引。首次收藏前校验公开门店，取消时撤回该门店的学习依据。学习开关不影响独立的收藏功能。四表时间字段使用 Unix 毫秒。

迁移目录：[roamly-identity](roamly-identity/src/main/resources/db/migration)。

#### admin_user

管理员账号；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`username` varchar(32)、`password_hash` varchar(100)、`display_name` varchar(64)、`role` varchar(32)、`status` varchar(16)、`force_password_change` tinyint unsigned、`last_login_time` timestamp（可空）、`created_by` bigint unsigned（可空）、`version` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_admin_user_role_status` | `role`、`status`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_admin_user_username` | `username` | 唯一 |

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

#### user

消费者账号；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`phone` varchar(11)、`password_hash` varchar(100)、`nick_name` varchar(16)、`icon` varchar(512)、`avatar_media_id` bigint unsigned（可空）、`nickname_updated_at` timestamp（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `id` | 主键 |
| `uk_user_avatar_media` | `avatar_media_id` | 唯一 |
| `uk_user_phone` | `phone` | 唯一 |

#### user_avatar_change

头像变更意图与恢复租约；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`operation_id` char(36)、`user_id` bigint unsigned、`media_id` bigint unsigned、`previous_media_id` bigint unsigned（可空）、`previous_icon` varchar(512)、`storage_path` varchar(512)（可空）、`stage` varchar(20)、`lease_token` char(36)、`lease_until` datetime(6)、`active_user_id` bigint unsigned（可空）、`created_at` datetime(6)、`updated_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_user_avatar_recovery` | `stage`、`lease_until`、`operation_id` | 二级索引 |
| `PRIMARY` | `operation_id` | 主键 |
| `uk_user_avatar_active_user` | `active_user_id` | 唯一 |

CHECK：`chk_user_avatar_change_stage`。

#### user_profile

消费者扩展资料；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`user_id` bigint unsigned、`gender` varchar(16)、`birthday` date（可空）、`current_city_code` varchar(16)、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_user_profile_city` | `current_city_code`、`user_id` | 二级索引 |
| `PRIMARY` | `user_id` | 主键 |

CHECK：`chk_user_profile_gender`。

### merchant（V6）

迁移目录：[roamly-merchant](roamly-merchant/src/main/resources/db/migration)。

#### city

城市字典；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`code` varchar(16)、`name` varchar(64)、`status` tinyint unsigned、`sort` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_city_status_sort` | `status`、`sort`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_city_code` | `code` | 唯一 |

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### district

区县字典；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`code` varchar(16)、`city_code` varchar(16)、`name` varchar(64)、`center_longitude` double（可空）、`center_latitude` double（可空）、`service_radius_km` decimal(8,2)（可空）、`status` tinyint unsigned、`sort` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_district_city_status_sort` | `city_code`、`status`、`sort`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_district_code` | `code` | 唯一 |

CHECK：`chk_district_location`。

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### merchant_account

商户与员工账号；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`phone` varchar(11)、`password_hash` varchar(100)、`nickname` varchar(64)、`avatar_media_id` bigint unsigned（可空）、`role` varchar(16)、`status` varchar(16)、`shop_id` bigint unsigned（可空）、`disabled_source` varchar(24)（可空）、`disabled_reason` varchar(500)（可空）、`disabled_at` timestamp（可空）、`last_login_time` timestamp（可空）、`version` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_merchant_account_shop_status_role` | `shop_id`、`status`、`role`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_merchant_account_phone` | `phone` | 唯一 |

CHECK：`chk_merchant_account_role`、`chk_merchant_account_status`、`chk_merchant_disabled_fields`、`chk_merchant_disabled_source`、`chk_merchant_role_binding`。

#### merchant_application

入驻申请与审核快照；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`merchant_account_id` bigint unsigned、`status` varchar(16)、`shop_name` varchar(128)（可空）、`license_number` varchar(64)（可空）、`legal_representative` varchar(64)（可空）、`contact_name` varchar(64)（可空）、`contact_phone` varchar(11)（可空）、`shop_type_id` bigint unsigned（可空）、`city_code` varchar(16)（可空）、`district` varchar(64)（可空）、`address` varchar(255)（可空）、`longitude` decimal(10,6)（可空）、`latitude` decimal(10,6)（可空）、`business_hours_json` json（可空）、`license_media_id` bigint unsigned（可空）、`gallery_media_ids_json` json（可空）、`settlement_account_name` varchar(64)（可空）、`settlement_bank_name` varchar(64)（可空）、`settlement_account_suffix` char(4)（可空）、`rejection_reason` varchar(500)（可空）、`submission_idempotency_key` varchar(128)（可空）、`review_decision` varchar(16)（可空）、`review_idempotency_key` varchar(128)（可空）、`review_request_fingerprint` char(64)（可空）、`submitted_at` timestamp（可空）、`reviewed_at` timestamp（可空）、`reviewer_admin_id` bigint unsigned（可空）、`approved_shop_id` bigint unsigned（可空）、`version` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_merchant_application_status_submitted` | `status`、`submitted_at`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_merchant_application_account` | `merchant_account_id` | 唯一 |
| `uk_merchant_application_approved_shop` | `approved_shop_id` | 唯一 |

CHECK：`chk_merchant_application_decision`、`chk_merchant_application_review_fields`、`chk_merchant_application_status`。

#### merchant_staff_invitation

员工邀请及接受幂等；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`shop_id` bigint unsigned、`inviter_account_id` bigint unsigned、`credential_digest` char(64)、`target_phone` varchar(11)、`target_role` varchar(16)、`status` varchar(16)、`expire_time` timestamp、`accepted_time` timestamp（可空）、`revoked_time` timestamp（可空）、`accepted_account_id` bigint unsigned（可空）、`issue_idempotency_key` varchar(128)、`issue_request_fingerprint` char(64)、`acceptance_idempotency_key` varchar(128)（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_staff_invitation_credential` | `target_phone`、`credential_digest`、`create_time` | 二级索引 |
| `idx_staff_invitation_shop_status` | `shop_id`、`status`、`expire_time` | 二级索引 |
| `idx_staff_invitation_target_status` | `target_phone`、`status`、`expire_time` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_staff_invitation_issue_key` | `inviter_account_id`、`issue_idempotency_key` | 唯一 |

CHECK：`chk_staff_invitation_role`、`chk_staff_invitation_status`。

#### shop

门店与经营状态；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`name` varchar(128)、`type_id` bigint unsigned、`city_code` varchar(16)、`district_code` varchar(16)（可空）、`images` varchar(1024)、`area` varchar(128)（可空）、`address` varchar(255)、`x` double unsigned、`y` double unsigned、`avg_price` bigint unsigned（可空）、`sold` int unsigned、`comments` int unsigned、`score` int unsigned、`open_hours` varchar(32)（可空）、`status` varchar(16)、`source_application_id` bigint unsigned、`business_hours_json` json、`activated_at` timestamp（可空）、`suspended_at` timestamp（可空）、`suspension_reason` varchar(500)（可空）、`status_changed_by_admin_id` bigint unsigned（可空）、`status_command_type` varchar(16)（可空）、`status_idempotency_key` varchar(128)（可空）、`status_request_fingerprint` char(64)（可空）、`version` int unsigned、`discovery_version` bigint unsigned、`create_time` timestamp（可空）、`update_time` timestamp（可空）。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `foreign_key_type` | `type_id` | 二级索引 |
| `idx_shop_status_city_district` | `status`、`city_code`、`district_code`、`id` | 二级索引 |
| `idx_shop_status_city_type` | `status`、`city_code`、`type_id`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_shop_source_application` | `source_application_id` | 唯一 |

CHECK：`chk_shop_activation`、`chk_shop_status`、`chk_shop_status_command`、`chk_shop_suspension`。

#### shop_review

消费认证点评；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`shop_id` bigint unsigned、`user_id` bigint unsigned、`verified_user_voucher_id` bigint unsigned（可空）、`score` tinyint unsigned、`content` varchar(2000)（可空）、`status` tinyint unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_review_shop_status_score` | `shop_id`、`status`、`score` | 二级索引 |
| `idx_review_shop_status_time` | `shop_id`、`status`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_review_shop_user` | `shop_id`、`user_id` | 唯一 |

#### shop_review_media

点评媒体关系；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`review_id` bigint unsigned、`media_asset_id` bigint unsigned、`sort` tinyint unsigned、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `id` | 主键 |
| `uk_review_media_asset` | `media_asset_id` | 唯一 |
| `uk_review_media_sort` | `review_id`、`sort` | 唯一 |

#### shop_type

门店类型；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`parent_id` bigint unsigned（可空）、`name` varchar(32)（可空）、`icon` varchar(255)（可空）、`sort` int unsigned（可空）、`create_time` timestamp（可空）、`update_time` timestamp（可空）。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_shop_type_parent` | `parent_id`、`sort`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

### platform（V8）

[V8 配置增量](roamly-platform/src/main/resources/db/migration/V8__ai_config.sql) 仅新增两张表，环境固定为 `cloud`。先备份并在副本验证恢复，通过 Flyway 顺序迁移。保留现有业务数据，禁止使用空库脚本覆盖现有库。语音服务无需数据库权限。平台只通过签名验证的 `POST /internal/v1/ai/sync` 分发配置。部署脚本生成单独的 `platform.ai.sync` 服务身份，平台以 `ROAMLY_AI_TRUSTED_KEYS` 受信映射核验调用方、作用域、签名与防重放标识。

`ai_config_head` 按服务端固定的 `env_code` 保存当前版本、草稿、乐观锁和策略代次。读取空库时返回未启用的版本 0，首次保存时才创建指针行。`ai_config_revision` 以环境与版本 ID 为联合主键，环境内版本号与幂等键摘要分别唯一，按环境和创建时间索引。每次保存、发布、回滚只追加新版本。配置只存部署别名，摘要为 UTF-8 原文的 SHA-256。历史回滚同样增加策略代次，不恢复旧凭据和旧交易许可。版本、指针与 `operation_audit_log` 的变更摘要在同一事务内写入。

实例由 `ROAMLY_AI_INSTANCE_ID` 标识，发布前用 `ROAMLY_AI_EXPECTED_INSTANCES` 设置逗号分隔的完整清单，单实例默认均为 `default`。发布时清单固化在版本记录中。Redis 保存本环境 120 秒确认记录和 20 秒实例心跳，每次约 2 秒拉取更新并续报加载结果。回执缺失不会减少目标数量。配置本身和管理员身份不进入通知通道。保留期只限制助手可读事实，不删除原始记忆。

缩短保留期时，校验与二次确认返回 `retentionImpact`，只统计新退出读取窗口的长期表达和未过期的浏览、收藏学习证据，并去重统计用户。平台使用专用的 `RAY_INTERNAL_RETENTION_KEY_ID`、`RAY_INTERNAL_RETENTION_PRIVATE_KEY` 签名，身份服务只给 `roamly-platform` 签发的 `identity.retention.preview` 作用域开放聚合值。无法得到数量时标为不可用，禁止提交缩短操作。本人手工设置、收藏关系、消费订单和个人身份信息不计入清理。

如需独立维护，先备份并验证恢复，在隔离副本核对生效窗口。仅身份服务的专用维护进程可运行 `AgentRetentionMaintenance`，不开放清理 API。必须额外激活 `memory-maintenance` profile，开启 `roamly.memory.maintenance.enabled=true`，并指定启动参数 `--memory-as-of=<已核对的 UTC 截点>`、`--memory-from-days=<原天数>`、`--memory-to-days=<新天数>`。默认仅输出预览。单独授权后，再用相同截点和窗口追加 `--memory-confirm-count=<已核对的证据总条数>` 才执行一批。条数变化时拒绝执行。每批至多 100 名用户，按人加锁重验范围、清空相关特征值并留下最小防回填和去重标记。后续批次重新预览，不将上述开关与参数保留在常驻进程。

迁移目录：[roamly-platform](roamly-platform/src/main/resources/db/migration)。

#### business_media_asset

经营媒体；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`uploader_merchant_account_id` bigint unsigned、`purpose` varchar(24)、`status` varchar(16)、`bucket_name` varchar(128)、`object_key` varchar(512)、`original_filename` varchar(255)、`mime_type` varchar(64)、`byte_size` bigint unsigned、`width` int unsigned、`height` int unsigned、`owner_type` varchar(32)（可空）、`owner_id` bigint unsigned（可空）、`sort_order` tinyint unsigned（可空）、`bound_at` timestamp（可空）、`expires_at` timestamp（可空）、`deleted_at` timestamp（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_business_media_owner` | `owner_type`、`owner_id`、`purpose`、`sort_order`、`id` | 二级索引 |
| `idx_business_media_status_expiry` | `status`、`expires_at`、`id` | 二级索引 |
| `idx_business_media_uploader_status_expiry` | `uploader_merchant_account_id`、`status`、`expires_at`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_business_media_object_key` | `object_key` | 唯一 |

CHECK：`chk_business_media_owner`、`chk_business_media_purpose`、`chk_business_media_status`。

#### business_media_voucher_binding_state

商品媒体绑定恢复；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`product_id` bigint unsigned、`operation_id` varchar(128)、`merchant_account_id` bigint unsigned、`previous_cover_media_id` bigint unsigned（可空）、`previous_detail_media_ids` json、`target_cover_media_id` bigint unsigned（可空）、`target_detail_media_ids` json、`state` varchar(16)、`created_at` datetime(6)、`updated_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `product_id` | 主键 |
| `uk_voucher_media_operation` | `operation_id` | 唯一 |

CHECK：`chk_voucher_media_binding_state`。

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### media_asset

消费者媒体；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`owner_user_id` bigint unsigned、`storage_path` varchar(512)、`mime_type` varchar(64)、`file_size` bigint unsigned、`width` int unsigned、`height` int unsigned、`status` tinyint unsigned、`bound_type` tinyint unsigned（可空）、`bound_id` bigint unsigned（可空）、`expire_time` timestamp（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_media_bound` | `bound_type`、`bound_id`、`id` | 二级索引 |
| `idx_media_owner_status` | `owner_user_id`、`status`、`id` | 二级索引 |
| `idx_media_status_expire` | `status`、`expire_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_media_storage_path` | `storage_path` | 唯一 |

#### media_post_binding_state

动态媒体绑定恢复；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`post_id` bigint unsigned、`operation_id` varchar(128)、`owner_user_id` bigint unsigned、`previous_media_ids` json、`target_media_ids` json、`state` varchar(16)、`created_at` datetime(6)、`updated_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `post_id` | 主键 |
| `uk_post_media_operation` | `operation_id` | 唯一 |

CHECK：`chk_post_media_binding_state`。

#### media_review_binding_state

点评媒体绑定恢复；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`review_id` bigint unsigned、`operation_id` varchar(128)、`owner_user_id` bigint unsigned、`previous_media_ids` json、`target_media_ids` json、`state` varchar(16)、`created_at` datetime(6)、`updated_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `review_id` | 主键 |
| `uk_review_media_operation` | `operation_id` | 唯一 |

CHECK：`chk_review_media_binding_state`。

#### media_user_avatar_binding

头像绑定与取消墓碑；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`operation_id` char(36)、`owner_user_id` bigint unsigned、`media_id` bigint unsigned、`previous_media_id` bigint unsigned（可空）、`storage_path` varchar(512)（可空）、`original_expire_time` datetime(6)（可空）、`state` varchar(16)、`active_owner_id` bigint unsigned（可空）、`created_at` datetime(6)、`updated_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_user_avatar_owner` | `owner_user_id`、`created_at` | 二级索引 |
| `PRIMARY` | `operation_id` | 主键 |
| `uk_user_avatar_active_owner` | `active_owner_id` | 唯一 |

CHECK：`chk_user_avatar_binding_state`。

#### operation_audit_log

追加式操作审计；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`actor_type` varchar(16)、`actor_id` bigint unsigned（可空）、`action` varchar(64)、`object_type` varchar(32)、`object_id` varchar(64)（可空）、`result` varchar(16)、`reason` varchar(500)（可空）、`trace_id` varchar(64)（可空）、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_audit_action_time` | `action`、`create_time`、`id` | 二级索引 |
| `idx_audit_actor_time` | `actor_type`、`actor_id`、`create_time`、`id` | 二级索引 |
| `idx_audit_object_time` | `object_type`、`object_id`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

### content（V3）

迁移目录：[roamly-content](roamly-content/src/main/resources/db/migration)。

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### content_section

内容分区；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`code` varchar(32)、`name` varchar(32)、`description` varchar(255)（可空）、`icon` varchar(255)（可空）、`cover` varchar(255)（可空）、`allow_shop_visit` tinyint unsigned、`status` tinyint unsigned、`sort` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_section_status_sort` | `status`、`sort`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_section_code` | `code` | 唯一 |

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### follow

用户关注；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint、`user_id` bigint unsigned、`follow_user_id` bigint unsigned、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_follow_target_user` | `follow_user_id`、`user_id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_follow_user_target` | `user_id`、`follow_user_id` | 唯一 |

#### post

动态；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`user_id` bigint unsigned、`section_id` bigint unsigned、`shop_visit` tinyint unsigned、`shop_id` bigint unsigned（可空）、`city_code` varchar(16)、`district_code` varchar(16)（可空）、`location_geohash` varchar(12)（可空）、`location_label` varchar(128)（可空）、`title` varchar(120)（可空）、`content` varchar(5000)、`liked_count` int unsigned、`comment_count` int unsigned、`status` tinyint unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_post_city_district_status_time` | `city_code`、`district_code`、`status`、`create_time`、`id` | 二级索引 |
| `idx_post_city_geohash_status_time` | `city_code`、`location_geohash`、`status`、`create_time`、`id` | 二级索引 |
| `idx_post_city_status_time` | `city_code`、`status`、`create_time`、`id` | 二级索引 |
| `idx_post_section_status_time` | `section_id`、`status`、`create_time`、`id` | 二级索引 |
| `idx_post_shop_status_time` | `shop_id`、`status`、`create_time`、`id` | 二级索引 |
| `idx_post_user_status_time` | `user_id`、`status`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### post_comment

评论与回复；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`post_id` bigint unsigned、`user_id` bigint unsigned、`root_id` bigint unsigned（可空）、`parent_id` bigint unsigned（可空）、`reply_to_user_id` bigint unsigned（可空）、`content` varchar(1000)（可空）、`liked_count` int unsigned、`reply_count` int unsigned、`author_replied` tinyint unsigned、`status` tinyint unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_comment_parent_status` | `parent_id`、`status`、`id` | 二级索引 |
| `idx_comment_post_root_time` | `post_id`、`root_id`、`status`、`create_time`、`id` | 二级索引 |
| `idx_comment_root_status_time` | `root_id`、`status`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### post_comment_like

评论点赞；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`comment_id` bigint unsigned、`user_id` bigint unsigned、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_comment_like_user_time` | `user_id`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_comment_like_comment_user` | `comment_id`、`user_id` | 唯一 |

#### post_like

动态点赞；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`post_id` bigint unsigned、`user_id` bigint unsigned、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_post_like_user_time` | `user_id`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_post_like_post_user` | `post_id`、`user_id` | 唯一 |

#### post_media

动态媒体关系；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`post_id` bigint unsigned、`media_asset_id` bigint unsigned、`sort` tinyint unsigned、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `id` | 主键 |
| `uk_post_media_asset` | `media_asset_id` | 唯一 |
| `uk_post_media_sort` | `post_id`、`sort` | 唯一 |

#### section_follow

分区关注；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`user_id` bigint unsigned、`section_id` bigint unsigned、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_section_follow_section_time` | `section_id`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_section_follow_user_section` | `user_id`、`section_id` | 唯一 |

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

### product（V3）

#### product_dining_fact

主键 `product_id` 逻辑关联商品。记录已核对的人数上下限、辣度、冷热、依据来源及核验时间。未知值允许为空，不把缺失信息推断成满足硬性条件。无物理外键。三城开发种子导入后可选用 [演示补充脚本](docs/agent-product-demo.sql) 为匹配的 31 个餐饮套餐补充模拟信息，保留已有记录，模拟资料的 `verified_at` 为空。

迁移目录：[roamly-product](roamly-product/src/main/resources/db/migration)。

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

#### voucher_package_item

套餐明细；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`product_id` bigint unsigned、`name` varchar(80)、`quantity` int unsigned、`unit` varchar(16)、`unit_price_amount` bigint unsigned（可空）、`sort_order` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_voucher_package_item_product` | `product_id`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_voucher_package_item_product_sort` | `product_id`、`sort_order` | 唯一 |

#### voucher_product

商品与库存销量；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`shop_id` bigint unsigned、`product_type` varchar(16)、`title` varchar(120)（可空）、`sub_title` varchar(255)（可空）、`cover_media_id` bigint unsigned（可空）、`detail_media_ids_json` json、`price_amount` bigint unsigned（可空）、`market_amount` bigint unsigned（可空）、`merchant_subsidy_amount` bigint unsigned、`platform_discount_amount` bigint unsigned、`face_value_amount` bigint unsigned（可空）、`minimum_spend_amount` bigint unsigned（可空）、`total_use_count` int unsigned（可空）、`total_stock` int unsigned、`available_stock` int unsigned、`sold_count` int unsigned、`purchase_limit` int unsigned、`sale_begin_time` timestamp（可空）、`sale_end_time` timestamp（可空）、`validity_type` varchar(32)（可空）、`valid_begin_time` timestamp（可空）、`valid_end_time` timestamp（可空）、`valid_days` int unsigned（可空）、`usage_rules_json` json、`excluded_dates_json` json、`reservation_required` tinyint unsigned、`reservation_notice` varchar(500)（可空）、`stackable` tinyint unsigned、`refund_anytime` tinyint unsigned、`refund_expired` tinyint unsigned、`review_status` varchar(16)、`sale_status` varchar(16)（可空）、`rejection_reason` varchar(500)（可空）、`submission_idempotency_key` varchar(128)（可空）、`submission_request_fingerprint` char(64)（可空）、`submitted_at` timestamp（可空）、`review_decision` varchar(16)（可空）、`review_idempotency_key` varchar(128)（可空）、`review_request_fingerprint` char(64)（可空）、`reviewed_at` timestamp（可空）、`reviewer_admin_id` bigint unsigned（可空）、`version` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_voucher_product_public` | `shop_id`、`review_status`、`sale_status`、`sale_begin_time`、`sale_end_time`、`id` | 二级索引 |
| `idx_voucher_product_shop_review` | `shop_id`、`review_status`、`update_time`、`id` | 二级索引 |
| `idx_voucher_product_submission` | `submission_idempotency_key` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### voucher_product_cash_rule

代金券规则；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`product_id` bigint unsigned、`face_value_amount` bigint unsigned（可空）、`minimum_spend_amount` bigint unsigned（可空）、`description` varchar(500)（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `product_id` | 主键 |

#### voucher_product_detail

商品详情；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`product_id` bigint unsigned、`section_type` varchar(32)、`title` varchar(80)、`content` varchar(4000)、`sort_order` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_voucher_product_detail_product` | `product_id`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_voucher_product_detail_order` | `product_id`、`sort_order` | 唯一 |

#### voucher_product_discount_rule

折扣券规则；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`product_id` bigint unsigned、`discount_text` varchar(80)（可空）、`applicable_scope` varchar(255)（可空）、`usage_period_text` varchar(120)（可空）、`description` varchar(500)（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `product_id` | 主键 |

#### voucher_product_multi_use_rule

次卡规则；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`product_id` bigint unsigned、`total_use_count` int unsigned（可空）、`use_unit` varchar(16)（可空）、`description` varchar(500)（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `product_id` | 主键 |

#### voucher_product_tag

商品标签；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`product_id` bigint unsigned、`text` varchar(32)、`icon_key` varchar(32)、`color_token` varchar(32)（可空）、`sort_order` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_voucher_product_tag_product` | `product_id`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_voucher_product_tag_order` | `product_id`、`sort_order` | 唯一 |

### trade（V8）

V8 增加可空 `voice_trade_action.assistant_epoch`，用于确认时校验服务和会话版本。不回填历史确认卡。

#### voice_trade_action

确认卡由交易域管理。表 `voice_trade_action` 以 action_id 为主键，按 user_id、session_id 分别对 turn_id 和 context_version 建唯一约束。记录操作类型、目标、门店、商品名、数量、实付分、到期时间与结果订单 ID。提议有效期为 120 秒，提交时在原订单事务内条件更新。PENDING 可变为 SUCCEEDED、SUPERSEDED 或 REJECTED，过期的 PENDING 查询时返回 EXPIRED。表内不保存音频、转写、券码和登录令牌。 变更见 [V7](roamly-trade/src/main/resources/db/migration/V7__voice_trade_action.sql)。语音服务只维护 Redis 会话，无需授予数据库账号。

迁移目录：[roamly-trade](roamly-trade/src/main/resources/db/migration)。

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### product_global_commit_delivery

明确全局提交回调投递；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`global_xid` varchar(128)、`source_event_id` varchar(64)、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`last_failure_type` varchar(128)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)、`updated_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_product_global_commit_due` | `delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `PRIMARY` | `global_xid` | 主键 |
| `ux_product_global_commit_source_event` | `source_event_id` | 唯一 |

CHECK：`ck_product_global_commit_delivery_attempts`、`ck_product_global_commit_delivery_state`。

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

#### user_voucher

用户券及退款规则快照；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`user_id` bigint unsigned、`order_id` bigint、`sequence_no` int unsigned、`product_id` bigint unsigned、`shop_id` bigint unsigned、`voucher_code` varchar(64)、`voucher_code_hmac` char(64)（可空）、`voucher_code_last4` char(4)（可空）、`total_use_count` int unsigned、`remaining_use_count` int unsigned、`sale_amount` bigint unsigned、`merchant_subsidy_amount` bigint unsigned、`platform_discount_amount` bigint unsigned、`customer_paid_amount` bigint unsigned、`refund_anytime` tinyint unsigned、`refund_expired` tinyint unsigned、`status` varchar(16)、`valid_begin_time` timestamp（可空）、`expire_time` timestamp（可空）、`use_time` timestamp（可空）、`refund_time` timestamp（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_user_voucher_user_status_expire` | `user_id`、`status`、`expire_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_user_voucher_code` | `voucher_code` | 唯一 |
| `uk_user_voucher_code_hmac` | `voucher_code_hmac` | 唯一 |
| `uk_user_voucher_order` | `order_id`、`sequence_no` | 唯一 |

#### user_voucher_qr_code

固定二维码；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`voucher_id` bigint unsigned、`user_id` bigint unsigned、`token_key` char(32)、`token_version` int unsigned、`expire_time` timestamp（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_user_voucher_qr_user` | `user_id`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_user_voucher_qr_token_key` | `token_key` | 唯一 |
| `uk_user_voucher_qr_voucher` | `voucher_id` | 唯一 |

#### voucher_order

订单与金额快照；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint、`user_id` bigint unsigned、`product_id` bigint unsigned（可空）、`shop_id` bigint unsigned（可空）、`product_title` varchar(120)（可空）、`unit_price` bigint unsigned（可空）、`quantity` int unsigned、`total_amount` bigint unsigned（可空）、`merchant_subsidy_amount` bigint unsigned、`platform_discount_amount` bigint unsigned、`pay_amount` bigint unsigned（可空）、`order_source` varchar(32)（可空）、`deal_channel` varchar(32)（可空）、`promoter_role` varchar(32)（可空）、`promoter_name` varchar(64)（可空）、`content_address` varchar(500)（可空）、`pay_type` tinyint unsigned、`status` varchar(16)、`after_sale_status` varchar(24)、`payment_expire_time` timestamp（可空）、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`create_time` timestamp、`pay_time` timestamp（可空）、`use_time` timestamp（可空）、`refund_time` timestamp（可空）、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_order_product_user` | `product_id`、`user_id`、`id` | 二级索引 |
| `idx_order_status_payment_expire` | `status`、`payment_expire_time`、`id` | 二级索引 |
| `idx_order_user_after_sale` | `user_id`、`after_sale_status`、`update_time`、`id` | 二级索引 |
| `idx_order_user_status_time` | `user_id`、`status`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_voucher_order_user_idempotency` | `user_id`、`idempotency_key` | 唯一 |

#### voucher_redemption

核销及冻结收入；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`voucher_id` bigint unsigned、`order_id` bigint、`product_id` bigint unsigned、`shop_id` bigint unsigned、`merchant_account_id` bigint unsigned、`product_title` varchar(120)、`product_cover` varchar(500)（可空）、`shop_name` varchar(120)、`operator_name` varchar(64)、`redemption_method` varchar(24)、`merchant_note` varchar(500)（可空）、`use_count` int unsigned、`status` varchar(16)、`sale_amount` bigint unsigned、`merchant_subsidy_amount` bigint unsigned、`platform_discount_amount` bigint unsigned、`customer_paid_amount` bigint unsigned、`service_fee_base_amount` bigint unsigned、`service_fee_rate_bps` int unsigned、`service_fee_amount` bigint unsigned、`estimated_income_amount` bigint、`idempotency_key` varchar(128)、`preview_token_hash` char(64)（可空）、`reversal_reason` varchar(255)（可空）、`reversed_by_account_id` bigint unsigned（可空）、`redeemed_time` timestamp、`reversed_time` timestamp（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_voucher_redemption_shop_status_time` | `shop_id`、`status`、`redeemed_time`、`id` | 二级索引 |
| `idx_voucher_redemption_shop_time` | `shop_id`、`redeemed_time` | 二级索引 |
| `idx_voucher_redemption_voucher_time` | `voucher_id`、`redeemed_time` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_voucher_redemption_preview_token` | `preview_token_hash` | 唯一 |
| `uk_voucher_redemption_shop_key` | `shop_id`、`idempotency_key` | 唯一 |

### finance（V9）

迁移目录：[roamly-finance](roamly-finance/src/main/resources/db/migration)。

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### commission_rule

服务费规则；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`shop_id` bigint unsigned（可空）、`rate_bps` int unsigned、`effective_from` timestamp、`effective_to` timestamp（可空）、`version` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_commission_rule_scope_time` | `shop_id`、`effective_from`、`effective_to` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### fund_ledger_entry

不可变资金分录；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`shop_id` bigint unsigned（可空）、`order_id` bigint（可空）、`voucher_id` bigint unsigned（可空）、`business_event_id` varchar(128)、`entry_type` varchar(32)、`account_side` varchar(16)、`amount` bigint、`commission_rate_bps` int unsigned（可空）、`service_fee_base_amount` bigint unsigned（可空）、`occurred_time` timestamp、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_fund_ledger_shop_time` | `shop_id`、`occurred_time` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_fund_ledger_event_side` | `business_event_id`、`entry_type`、`account_side` | 唯一 |

#### payment_transaction

支付事实；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`order_id` bigint、`user_id` bigint unsigned、`idempotency_key` varchar(128)、`provider` varchar(16)、`status` varchar(32)、`amount` bigint unsigned、`failure_reason` varchar(255)（可空）、`created_time` timestamp、`updated_time` timestamp、`completed_order_id` bigint（可空）。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_payment_transaction_order_status` | `order_id`、`status` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_payment_transaction_completed_order` | `completed_order_id` | 唯一 |
| `uk_payment_transaction_order_key` | `order_id`、`idempotency_key` | 唯一 |

#### refund_order_decision_guard

同订单退款审核锁序守卫；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`order_id` bigint、`created_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `order_id` | 主键 |

#### settlement_attempt

结算执行租约；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`batch_id` bigint unsigned、`idempotency_key` varchar(128)、`status` varchar(24)、`request_amount` bigint、`mock_scenario` varchar(32)（可空）、`provider_reference` varchar(128)（可空）、`failure_reason` varchar(500)（可空）、`retry_count` int unsigned、`lease_owner` varchar(128)（可空）、`lease_until` timestamp（可空）、`next_retry_at` timestamp（可空）、`started_time` timestamp（可空）、`finished_time` timestamp（可空）、`created_time` timestamp、`updated_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_settlement_attempt_batch` | `batch_id`、`created_time`、`id` | 二级索引 |
| `idx_settlement_attempt_queue` | `status`、`next_retry_at`、`lease_until`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_settlement_attempt_key` | `idempotency_key` | 唯一 |

#### settlement_batch

结算批次；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`shop_id` bigint unsigned、`settlement_date` date、`status` varchar(16)、`total_amount` bigint、`failure_reason` varchar(255)（可空）、`version` int unsigned、`processed_time` timestamp（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_settlement_batch_date_id` | `settlement_date`、`id` | 二级索引 |
| `idx_settlement_batch_status_date` | `status`、`settlement_date` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_settlement_batch_shop_date` | `shop_id`、`settlement_date` | 唯一 |

#### settlement_item

账本结算归属；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`batch_id` bigint unsigned、`ledger_entry_id` bigint unsigned、`amount` bigint。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `id` | 主键 |
| `uk_settlement_item_batch_ledger` | `batch_id`、`ledger_entry_id` | 唯一 |
| `uk_settlement_item_ledger_entry` | `ledger_entry_id` | 唯一 |

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

#### voucher_refund

退款主单；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`voucher_id` bigint unsigned、`order_id` bigint、`user_id` bigint unsigned、`shop_id` bigint unsigned（可空）、`source` varchar(16)、`applicant_id` bigint unsigned（可空）、`amount` bigint unsigned、`status` varchar(16)、`reason` varchar(255)（可空）、`description` varchar(100)（可空）、`product_title` varchar(120)（可空）、`reject_reason` varchar(500)（可空）、`failure_code` varchar(64)（可空）、`failure_message` varchar(500)（可空）、`provider_refund_no` varchar(128)（可空）、`decision_status` varchar(24)、`execution_status` varchar(24)、`ticket_id` bigint unsigned（可空）、`execution_started_time` timestamp（可空）、`last_failure_time` timestamp（可空）、`retry_count` int unsigned、`approved_amount` bigint unsigned（可空）、`payment_provider` varchar(32)（可空）、`current_handler_id` bigint unsigned（可空）、`reviewer_admin_id` bigint unsigned（可空）、`review_note` varchar(500)（可空）、`version` int unsigned、`idempotency_key` varchar(128)、`requested_time` timestamp、`approved_time` timestamp（可空）、`processed_time` timestamp（可空）、`created_time` timestamp、`updated_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_voucher_refund_handler` | `current_handler_id`、`execution_status`、`id` | 二级索引 |
| `idx_voucher_refund_order_status` | `order_id`、`status` | 二级索引 |
| `idx_voucher_refund_shop_processed` | `shop_id`、`processed_time`、`id` | 二级索引 |
| `idx_voucher_refund_user_time` | `user_id`、`created_time` | 二级索引 |
| `idx_voucher_refund_workbench` | `decision_status`、`execution_status`、`requested_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_voucher_refund_idempotency` | `idempotency_key` | 唯一 |

#### voucher_refund_attempt

退款执行租约与尝试；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`refund_id` bigint unsigned、`refund_item_id` bigint unsigned（可空）、`idempotency_key` varchar(128)、`status` varchar(24)、`mock_scenario` varchar(32)（可空）、`request_amount` bigint unsigned、`provider_refund_no` varchar(128)（可空）、`failure_code` varchar(64)（可空）、`failure_message` varchar(500)（可空）、`retry_count` int unsigned、`lease_owner` varchar(128)（可空）、`lease_until` timestamp（可空）、`next_retry_at` timestamp（可空）、`started_time` timestamp（可空）、`finished_time` timestamp（可空）、`created_time` timestamp、`updated_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_voucher_refund_attempt_queue` | `status`、`next_retry_at`、`lease_until`、`id` | 二级索引 |
| `idx_voucher_refund_attempt_refund` | `refund_id`、`created_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_voucher_refund_attempt_key` | `idempotency_key` | 唯一 |

#### voucher_refund_item

逐券退款项；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`refund_id` bigint unsigned、`voucher_id` bigint unsigned、`order_item_id` bigint unsigned（可空）、`redeemed` tinyint unsigned、`sale_amount` bigint unsigned、`customer_paid_amount` bigint unsigned、`platform_subsidy_amount` bigint unsigned、`merchant_subsidy_amount` bigint unsigned、`service_fee_amount` bigint unsigned、`refundable_amount` bigint unsigned、`refund_amount` bigint unsigned、`status` varchar(24)、`reversed_income_amount` bigint、`refunded_service_fee_amount` bigint unsigned、`created_time` timestamp、`updated_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_voucher_refund_item_refund_status` | `refund_id`、`status`、`id` | 二级索引 |
| `idx_voucher_refund_item_voucher_status` | `voucher_id`、`status`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_voucher_refund_item_voucher` | `refund_id`、`voucher_id` | 唯一 |

### support（V2）

迁移目录：[roamly-support](roamly-support/src/main/resources/db/migration)。

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### customer_service_attachment

客服附件元数据；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`ticket_id` bigint unsigned、`message_id` bigint unsigned（可空）、`status` varchar(16)、`uploader_type` varchar(16)、`uploader_id` bigint unsigned（可空）、`object_key` varchar(500)、`bucket_name` varchar(128)、`original_filename` varchar(255)、`mime_type` varchar(100)、`byte_size` bigint unsigned、`expires_at` timestamp（可空）、`bound_at` timestamp（可空）、`deleted_at` timestamp（可空）、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_customer_service_attachment_message` | `message_id`、`status`、`id` | 二级索引 |
| `idx_customer_service_attachment_temporary` | `uploader_type`、`uploader_id`、`status`、`expires_at`、`id` | 二级索引 |
| `idx_customer_service_attachment_ticket` | `ticket_id`、`status`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_customer_service_attachment_object` | `object_key` | 唯一 |

#### customer_service_message

公开消息/内部备注/系统消息；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`ticket_id` bigint unsigned、`sender_type` varchar(16)、`sender_id` bigint unsigned（可空）、`visibility` varchar(16)、`message_type` varchar(16)、`content` varchar(4000)（可空）、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_customer_service_message_ticket` | `ticket_id`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### customer_service_quick_reply

个人/团队快捷回复；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`title` varchar(80)、`content` varchar(2000)、`scope` varchar(16)、`owner_admin_id` bigint unsigned（可空）、`enabled` tinyint(1)、`sort_order` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_customer_service_quick_reply_visible` | `scope`、`owner_admin_id`、`enabled`、`sort_order`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### customer_service_read_cursor

账号已读游标；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`ticket_id` bigint unsigned、`reader_type` varchar(16)、`reader_id` bigint unsigned、`last_read_message_id` bigint unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_customer_service_read_cursor_message` | `last_read_message_id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_customer_service_read_cursor_reader` | `ticket_id`、`reader_type`、`reader_id` | 唯一 |

#### customer_service_tag

客服标签字典；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`code` varchar(32)、`name` varchar(64)、`color` varchar(16)、`enabled` tinyint(1)、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_customer_service_tag_enabled` | `enabled`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_customer_service_tag_code` | `code` | 唯一 |

#### customer_service_ticket

客服工单与SLA；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`ticket_no` varchar(32)、`type` varchar(32)、`status` varchar(24)、`priority` varchar(16)、`applicant_type` varchar(16)、`applicant_id` bigint unsigned、`related_user_id` bigint unsigned（可空）、`related_shop_id` bigint unsigned（可空）、`user_id` bigint unsigned（可空）、`shop_id` bigint unsigned（可空）、`order_id` bigint（可空）、`voucher_id` bigint unsigned（可空）、`refund_id` bigint unsigned（可空）、`redemption_id` bigint unsigned（可空）、`subject` varchar(160)、`description` varchar(2000)（可空）、`assignee_admin_id` bigint unsigned（可空）、`created_by_type` varchar(16)、`created_by_id` bigint unsigned（可空）、`first_response_time` timestamp（可空）、`last_response_time` timestamp（可空）、`waiting_customer_since` timestamp（可空）、`waiting_merchant_since` timestamp（可空）、`resolved_time` timestamp（可空）、`closed_time` timestamp（可空）、`reopen_deadline` timestamp（可空）、`last_message_time` timestamp（可空）、`sla_deadline` timestamp、`sla_breached` tinyint(1)、`has_internal_note` tinyint(1)、`version` int unsigned、`create_time` timestamp、`update_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_customer_service_ticket_applicant` | `applicant_type`、`applicant_id`、`last_message_time`、`id` | 二级索引 |
| `idx_customer_service_ticket_assignee` | `assignee_admin_id`、`status`、`update_time`、`id` | 二级索引 |
| `idx_customer_service_ticket_queue` | `sla_breached`、`status`、`priority`、`sla_deadline`、`id` | 二级索引 |
| `idx_customer_service_ticket_related_shop` | `related_shop_id`、`update_time`、`id` | 二级索引 |
| `idx_customer_service_ticket_related_user` | `related_user_id`、`update_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_customer_service_ticket_no` | `ticket_no` | 唯一 |

#### customer_service_ticket_tag

工单标签关系；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`ticket_id` bigint unsigned、`tag_id` bigint unsigned、`created_by_admin_id` bigint unsigned、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_customer_service_ticket_tag_filter` | `tag_id`、`ticket_id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |
| `uk_customer_service_ticket_tag` | `ticket_id`、`tag_id` | 唯一 |

#### customer_service_transfer

工单转交历史；业务事实；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`id` bigint unsigned、`ticket_id` bigint unsigned、`from_admin_id` bigint unsigned、`to_admin_id` bigint unsigned、`operator_admin_id` bigint unsigned、`reason` varchar(500)、`create_time` timestamp。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_customer_service_transfer_target` | `to_admin_id`、`create_time`、`id` | 二级索引 |
| `idx_customer_service_transfer_ticket` | `ticket_id`、`create_time`、`id` | 二级索引 |
| `PRIMARY` | `id` | 主键 |

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

### discovery（V4）

迁移目录：[roamly-discovery](roamly-discovery/src/main/resources/db/migration)。

#### command_deduplication

命令幂等与安全防重放；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`caller_service` varchar(64)、`command_type` varchar(96)、`idempotency_key` varchar(128)、`request_fingerprint` char(64)、`response_json` json（可空）、`completed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `caller_service`、`command_type`、`idempotency_key` | 主键 |

#### discovery_projection_checkpoint

全量校准轮次与游标；展示投影/校准；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`projection_name` varchar(96)、`source_service` varchar(64)、`last_event_id` varchar(64)（可空）、`last_occurred_at` datetime(6)（可空）、`last_aggregate_version` bigint unsigned（可空）、`updated_at` datetime(6)、`run_id` char(36)（可空）、`cursor_id` bigint unsigned、`run_state` varchar(16)、`started_at` datetime(6)（可空）、`completed_at` datetime(6)（可空）。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `projection_name`、`source_service` | 主键 |

CHECK：`chk_discovery_checkpoint_state`。

#### event_consumption

消费去重；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`consumer_name` varchar(96)、`event_id` varchar(64)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`consumed_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `PRIMARY` | `consumer_name`、`event_id` | 主键 |

#### event_outbox

本地可靠事件；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`event_id` varchar(64)、`event_type` varchar(96)、`aggregate_type` varchar(64)、`aggregate_id` varchar(64)、`aggregate_version` bigint、`occurred_at` datetime(6)、`trace_id` varchar(128)、`producer_service` varchar(64)、`topic` varchar(96)、`payload` json、`global_xid` varchar(128)（可空）、`global_outcome` varchar(16)、`outcome_evidence` varchar(255)（可空）、`delivery_state` varchar(16)、`attempts` int、`available_at` datetime(6)、`lease_token` varchar(64)（可空）、`lease_until` datetime(6)（可空）、`confirmed_at` datetime(6)（可空）、`created_at` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ix_outbox_aggregate` | `aggregate_type`、`aggregate_id`、`aggregate_version` | 二级索引 |
| `ix_outbox_delivery` | `global_outcome`、`delivery_state`、`available_at`、`lease_until` | 二级索引 |
| `ix_outbox_xid` | `global_xid`、`global_outcome` | 二级索引 |
| `PRIMARY` | `event_id` | 主键 |

CHECK：`ck_outbox_delivery`、`ck_outbox_outcome`、`ck_outbox_version`。

#### product_discovery_projection

商品展示投影；展示投影/校准；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`product_id` bigint unsigned、`shop_id` bigint unsigned、`title` varchar(120)（可空）、`sub_title` varchar(255)（可空）、`product_type` varchar(16)、`price_amount` bigint unsigned（可空）、`market_amount` bigint unsigned（可空）、`total_use_count` int unsigned（可空）、`sold_count` int unsigned、`available_stock` int unsigned、`review_status` varchar(16)、`sale_status` varchar(16)（可空）、`sale_begin_time` datetime（可空）、`sale_end_time` datetime（可空）、`aggregate_version` bigint unsigned、`occurred_at` datetime(6)、`projected_at` datetime(6)、`bootstrap_run_id` char(36)（可空）。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_product_discovery_bootstrap` | `bootstrap_run_id`、`projected_at`、`product_id` | 二级索引 |
| `idx_product_discovery_shop_sale` | `shop_id`、`review_status`、`sale_status`、`available_stock`、`sale_begin_time`、`sale_end_time`、`product_id` | 二级索引 |
| `idx_product_discovery_shop_sold` | `shop_id`、`sold_count`、`price_amount`、`product_id` | 二级索引 |
| `PRIMARY` | `product_id` | 主键 |

#### shop_discovery_projection

门店展示投影；展示投影/校准；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`shop_id` bigint unsigned、`name` varchar(128)、`type_id` bigint unsigned、`category_id` bigint unsigned、`category_name` varchar(64)、`type_name` varchar(64)、`city_code` varchar(16)、`district_code` varchar(16)（可空）、`images` varchar(1024)、`area` varchar(128)（可空）、`address` varchar(255)、`longitude` double、`latitude` double、`avg_price` bigint unsigned（可空）、`sold` int unsigned、`comments` int unsigned、`score` int unsigned、`open_hours` varchar(32)（可空）、`status` varchar(16)、`aggregate_version` bigint unsigned、`occurred_at` datetime(6)、`projected_at` datetime(6)、`bootstrap_run_id` char(36)（可空）。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `idx_shop_discovery_bootstrap` | `bootstrap_run_id`、`projected_at`、`shop_id` | 二级索引 |
| `idx_shop_discovery_boundary` | `status`、`city_code`、`category_id`、`type_id`、`shop_id` | 二级索引 |
| `idx_shop_discovery_district` | `city_code`、`district_code`、`status`、`shop_id` | 二级索引 |
| `PRIMARY` | `shop_id` | 主键 |

CHECK：`chk_shop_discovery_category`、`chk_shop_discovery_score`、`chk_shop_discovery_status`。

#### undo_log

Seata AT回滚；技术状态；隔离范围为所属服务数据库。账号/门店/用户资源权限由应用按相关字段校验。

`branch_id` bigint、`xid` varchar(128)、`context` varchar(128)、`rollback_info` longblob、`log_status` int、`log_created` datetime(6)、`log_modified` datetime(6)。

| 约束/索引 | 字段 | 类型 |
|---|---|---|
| `ux_undo_log` | `xid`、`branch_id` | 唯一 |

## 重要约束的业务意义

| 约束 | 防止的问题 |
|---|---|
| voucher_order 用户+幂等键唯一 | 同请求重复下单 |
| user_voucher 订单+sequence_no唯一 | 同订单重复发券 |
| payment_transaction.completed_order_id生成列唯一 | 同订单重复完成支付 |
| voucher_redemption预览摘要唯一 | 同预览令牌重复确认 |
| fund_ledger_entry 业务事件+类型+账户侧唯一 | 重复消息重复入账 |
| settlement_batch 门店+日期唯一 | 重复生成结算批次 |
| settlement_item.ledger_entry_id唯一 | 同账本进入不同结算批次 |
| event_consumption consumer_name+event_id | 同消费者重复效果 |
| shop_review 门店+用户唯一 | 同用户同店多条有效点评 |
| 头像恢复活动操作生成列唯一 | 同用户多个活动变更 |

本次文档核对只读取结构元数据，不执行DDL或读取业务行。空库迁移与资金行为证据保留原路径，见[验证数据](docs/README.md#验证数据)。

## 三城精品开发数据

商户库新增 V6__curated_city_catalog.sql。新增西安 610100、碑林 610103、莲湖 610104、雁塔 610113 和西宁城西 630104。无新增业务字段。测试业务数据不进入 Flyway。

开发验收使用 [curated_snapshot.py](scripts/curated_snapshot.py) 创建 identity、merchant、product、content、platform、trade、finance、support 和 discovery 九个独立库。全量基线应有 57 家门店、108 个在售商品、60 条动态、240 条点评和 52 笔订单。对比商户、商品、媒体归属、内容正文、订单金额与附近页两份投影。运行中实例仍需独立核查事件消费和引导任务。


## 环境独立迁移（2026-12-28）

按顺序部署 platform Flyway V9、V10，再升级 voice 与网关。ai_usage_event 以环境和调用 ID 去重。ops_alert 以环境、来源和活动指纹去重，恢复后再次发生将生成新记录。ops_alert_read 以告警和管理员区分已读。应用回退保留新增表与历史记录。


## 微信订阅

identity V7、V8 增加 subscription_channel（应用、场景、私有模板和启用状态）、subscription_grant（用户单次意愿）和 subscription_log（配置审计与投递幂等）。发送记录按应用、场景、用户、业务事件唯一。trade V9、finance V10、support V4 各自增加 subscription_nonce，通过主键约束拒绝签名重放。业务服务不保存 OpenID。回退应用时保留新增表与事件记录，避免重复推送。
