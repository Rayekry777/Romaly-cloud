# 文档导航

新建开发环境请先看[全新虚拟机首装](FRESH_VM.md)。现有环境更新请看[部署指南](DEPLOYMENT.md)。

从[项目介绍](../README.md)了解业务、架构、技术栈与服务划分；下面的文档只描述当前实现和使用方式。

## 阅读与开发

| 文档 | 用途 |
|---|---|
| [开发契约](../BACKEND_DEVELOPMENT.md) | 服务边界、接口、编码、事务和验证规范 |
| [数据库结构](../DATABASE_SCHEMA.md) | 当前九库表、字段类型、主键、唯一约束和索引 |
| [本地开发](LOCAL_DEVELOPMENT.md) | 构建测试、IDEA、配置与SSH隧道 |
| [AI 语音助手](VOICE_ASSISTANT.md) | 真实模型与额度、逐店输出、记忆与会话历史、音频票据、确认卡和故障排查 |
| [配置参考](CONFIGURATION.md) | 应用变量、默认值、敏感性与Profile |

## 部署与运维

| 文档 | 用途 |
|---|---|
| [开发机验收](DEV_VM_129.md) | 现有开发网关、微信开发者工具联调结果与时区设置 |
| [部署指南](DEPLOYMENT.md) | 通用首次搭建流程、组件装配、初始化与版本更新 |
| [日常运维与排障](OPERATIONS_RUNBOOK.md) | 目标参数、状态、日志、应用启停与常见故障 |
| [备份恢复与回滚](BACKUP_RESTORE.md) | 维护窗口、校验、隔离恢复和前向兼容回滚 |

## 核心解决方案

- [服务边界与安全](solutions/SERVICE_BOUNDARIES.md)：独立数据、内部签名、权限、网关与限流。
- [交易与资金一致性](solutions/TRANSACTION_CONSISTENCY.md)：下单、支付、核销、退款和结算。
- [可靠消息与发现投影](solutions/RELIABLE_EVENTS.md)：Outbox、Inbox、UNKNOWN恢复、死信和全量校准。
- [媒体、实时与观测](solutions/PLATFORM_RUNTIME.md)：私有对象、补偿、实时连接、任务及追踪。

## 验证数据

以下目录保留机器数据，供既有生成器和测试读取，不属于日常操作步骤。修改目录会破坏脚本依赖，历史失败证据不代表当前能力状态。

| 数据 | 入口与用途 |
|---|---|
| 公开操作与归属 | [implementation-matrix.json](baseline/implementation-matrix.json)、[operations.json](baseline/operations.json) |
| 已解释契约差异 | [contract-drift.json](baseline/contract-drift.json) |
| 语音接口和对话核心 | [助手 HTTP 操作归属](baseline/voice-operations.json)、[AI 管理操作归属](baseline/ai-admin-operations.json)、[对话核心校验清单](voice-core.json) |
| 运行OpenAPI快照 | [openapi目录](openapi)，当前接口仍以实际端点为准 |
| 表归属与技术表 | [table-ownership.json](table-ownership.json)、[service-technical-tables.json](service-technical-tables.json) |
| 最终业务验收 | [parity-final.json](verification/parity-final.json)、[final-delivery.json](verification/final-delivery.json) |
| 数据库与迁移 | [database-boundaries.json](verification/database-boundaries.json)、[flyway-empty-databases.json](verification/flyway-empty-databases.json) |
| 运行恢复 | [operations-final.json](verification/operations-final.json)、[backup-restore-final.json](verification/backup-restore-final.json) |
| 观测 | [observability-final.json](verification/observability-final.json) |

过程性Markdown已提炼到以上文档，旧开发过程可通过Git历史查询。机器证据中的历史Git SHA、文件名和旧描述保留原值，不为文档整理改写验收事实。
