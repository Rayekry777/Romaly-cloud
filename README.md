# Roamly Cloud

Roamly Cloud 是面向本地生活场景的 Java 微服务后端，连接消费者、商户与平台管理端。消费者可以发现门店、购买团购券、发布社区内容并发起售后；商户管理门店、员工、商品和核销；平台管理入驻审核、商品审核、资金结算与客服。

项目由 Roamly 单体等价拆分而来，保留既有接口、权限、交易状态机和金额规则。当前交付是**单机部署、Mock 支付／退款／结算渠道的测试版**，适合学习、演示和集成验证。

## AI 语音助手

消费者可以从小程序进入“问问 Roamly”，通过文字或语音找店、看点评、比较套餐、查订单和券包。例如在套餐页问“这个套餐多少钱”，接着说“买第一个”，页面会展示门店、数量和实付金额。确认卡有效期为 120 秒，可以说“算了”撤回。

`roamly-voice` 用 Redis 保存对话上下文，调用已有服务获取业务数据。只有点击确认卡才会向 `roamly-trade` 提交下单或取消请求。交易服务校验归属和报价，按原订单流程执行。付款仍需用户在订单页发起。

**当前开发机**已通过微信开发者工具验证文字找店、套餐查价、购买预览和撤回。问答使用本地规则，未启用外部模型和音频。微服务端点击提交、真实麦克风和播放仍待端到端验证。

[启动与接口协议](docs/VOICE_ASSISTANT.md) · [配置清单](docs/CONFIGURATION.md#roamly-voice) · [开发机验收](docs/DEV_VM_129.md)

## 功能概览

| 领域 | 业务能力 |
|---|---|
| 身份 | 消费者与管理员登录、资料、头像、账号治理；商户身份由商户域管理 |
| 商户门店 | 入驻审核、门店治理、员工邀请与停用、城市区县、消费认证点评 |
| 社区 | 分区、动态、评论、点赞、关注和内容流 |
| 商品 | 四类券型、套餐与使用规则、审核、补贴、上下架、库存和销量 |
| 交易 | 订单确认、幂等下单、15 分钟关单、支付、发券、二维码、核销与撤销 |
| 财务 | 退款审核与执行、重试恢复、服务费、追加式账本、T+1 结算和导出 |
| 客服 | 工单、公开消息与内部备注、私有附件、转交、标签、快捷回复和 SLA |
| 发现 | 门店与商品投影、筛选、评分排序、代表券和全候选排序后分页 |
| AI 助手 | 带页面上下文的多轮问答、语音转写与播报、购买和取消预览、操作结果回查 |

## 系统架构

```mermaid
flowchart TB
  Client["消费者 / 商户 / 管理端"] --> GW["Gateway：精确路由、CORS、限流"]
  GW --> ID["identity"]
  GW --> ME["merchant"]
  GW --> PL["platform"]
  GW --> CO["content"]
  GW --> PR["product"]
  GW -->|"订单与确认卡提交、回查"| TR["trade"]
  GW -->|"会话、轮次与音频"| VO["voice"]
  VO -->|"校验消费者"| ID
  VO -->|"只读查询"| DI & ME & CO & PR
  VO -->|"本人摘要、提议与撤回"| TR
  VO -.->|"按配置启用"| AI["DashScope 意图识别与语音服务"]
  GW --> FI["finance"]
  GW --> SU["support"]
  GW --> DI["discovery"]
  TR -->|"签名内部 HTTP"| PR
  TR -->|"短全局事务"| FI
  SU -->|"权威上下文"| ID
  ME -->|"消费资格"| TR
  ID & ME & PL & CO & PR & TR & FI & SU & DI --> DB["MySQL：九个独立库、独立账号"]
  ID & ME & PL & CO & PR & TR & FI & SU & DI & VO --> NC["Nacos：服务发现"]
  PR & ME & TR & FI --> MQ["RocketMQ + 本地 Outbox"]
  MQ --> DI
  MQ --> PL
  TR & PR & FI --> TC["Seata：AT 协调"]
  GW & ID & ME & PL & TR & VO --> RD["Redis：会话、锁、限流、实时扇出"]
  PL --> S3["SeaweedFS：私有 S3 对象"]
  JOB["XXL-JOB"] -->|"内网执行器"| PL & TR & FI & DI
  GW & ID & ME & PL & CO & PR & TR & FI & SU & DI & VO --> OBS["OpenTelemetry / Prometheus / Loki / Tempo"]
  OBS --> GF["Grafana + Alertmanager"]
```

图中展示主要关系；完整权限与数据边界见[服务边界与安全](docs/solutions/SERVICE_BOUNDARIES.md)。外部统一使用 `/api/v1/**`，Gateway 不开放 `/internal/**`。服务间通过 OpenFeign 与签名请求交换最小 DTO，各服务独占写入自己的数据。

## 服务与模块

| 模块 | 职责与数据边界 |
|---|---|
| roamly-gateway | 214 项基线、14 项别名、5 项助手 HTTP 操作及独立的 WebSocket 升级路由，负责请求头清理、限流和测试文档聚合 |
| roamly-identity | 消费者、资料和管理员 |
| roamly-merchant | 商户身份、入驻、员工、门店、地域、分类与点评 |
| roamly-platform | 媒体元数据、对象访问、操作审计和实时连接 |
| roamly-content | 社区内容与互动关系 |
| roamly-product | 商品主数据、规则、库存和销量 |
| roamly-trade | 订单、用户券、二维码、核销及确认卡的生成、确认和回查。V7 建立 `voice_trade_action` |
| roamly-voice | 消费者对话、工具调用和音频通道。使用 Redis，无独立 MySQL 库 |
| roamly-finance | 支付、退款、资金账本、服务费和结算 |
| roamly-support | 工单、消息、附件元数据及客服工作台 |
| roamly-discovery | 展示查询投影；不能作为库存、资金、履约或权限判断依据 |
| roamly-api | 通用结果、约束和共享协议；不共享业务 Entity |
| roamly-clients | 最小内部 DTO、Feign 客户端、身份与追踪传播 |
| roamly-infrastructure | Outbox、Inbox、命令去重、签名、消息和事务基础组件 |
| verification/* | 兼容、内部调用、消息和事务探针，不是业务服务 |

## 源码目录

业务代码统一使用 `com.roamly.<服务名>`，每个服务先按职责分目录，再在需要时细分。以交易服务为例：

```text
roamly-trade/
  src/main/java/com/roamly/trade/
    TradeApplication.java   # 启动入口，根包只保留 Application
    controller/             # HTTP 接口与请求校验
      internal/             # 仅服务间访问的接口
    service/                # 业务能力、编排
      impl/                 # Service 实现与内部规则辅助类
    repository/             # 本服务的数据访问
    mapper/                 # MyBatis 映射接口
    dto/                    # 请求与命令模型
    vo/                     # 返回模型
    security/               # 身份、权限与签名校验
    client/                 # 本服务调用其他服务的适配层
    transaction/            # 短事务处理
    event/                  # 事件发布、消费与处理
    job/                    # 调度、恢复与补偿任务
    config/                 # Spring 配置
  src/test/java/com/roamly/trade/
    ...                     # 与主要被测类对应的职责目录
  src/main/resources/
    application.yml
    db/migration/           # 本服务有序 Flyway 迁移
```

各服务按实际能力拥有 `entity`、`enums`、`exception`、`result`、`utils` 等目录；platform 另外按 `storage`、`realtime` 组织对象存储与实时连接，finance 按 `channel` 组织渠道适配。没有对应代码时不建空目录。

公共模块遵守另一层边界：`roamly-api` 按领域保存共享协议；`roamly-clients` 按**调用目标**分为 identity、merchant、platform 等包；`roamly-infrastructure` 按 event、security、observability 分组。公共模块不放业务 Entity、Mapper 或业务实现。

`scripts` 为本地检查、运维与历史验收工具，`verification` 为独立探针；二者不作为业务服务启动。完整约定与本地结构检查命令见[开发契约](BACKEND_DEVELOPMENT.md#java包结构整理)。

## 技术栈与选型

下表是本仓库锁定和验收过的版本，不表示持续追随最新版。Java 依赖以根 POM/BOM 为准，服务端镜像以 Compose、构建脚本和发布清单为准。

| 分类 | 组件与版本 | 在项目中的作用 |
|---|---|---|
| 基础框架 | Java 21；Spring Boot 4.0.8；Cloud 2025.1.3；Alibaba 2025.1.0.0 | 统一运行基线、网关、服务发现和内部调用 |
| 数据访问 | MySQL 8.4；MyBatis-Plus 3.5.17；Flyway 11.14.1 | 独立库事务、条件更新和追加式迁移；部分能力使用 JDBC |
| 会话与并发 | Sa-Token 1.46.0；Redis 7.4；Redisson 3.52.0 | 三登录域隔离、即时禁用、用户商品锁和分布式协调 |
| 注册与调用 | Nacos 3.1.1；OpenFeign | 服务发现和最小权限内部 HTTP |
| 消息与事务 | RocketMQ 5.3.1；Seata 2.5.0 | 至少一次投递、可靠恢复及短数据库全局事务 |
| 存储与调度 | SeaweedFS 4.47；AWS S3 SDK 2.55.14；XXL-JOB 3.4.2 | 私有文件、可恢复任务与补偿扫描 |
| 接口文档 | Springdoc 3.0.3；Knife4j UI 5.2.1 | OpenAPI 与唯一 `/doc.html` 入口；使用纯 UI 资源适配 Boot 4 |
| 运行观测 | Boot OpenTelemetry；Prometheus 3.14.0；Grafana 13.2.2 | 指标、面板与统一追踪 |
| 日志与告警 | Loki 3.7.8；Alloy 1.20.1；Tempo 3.1.0；Alertmanager 0.34.1 | 集中日志、OTLP、Trace 查询和内网告警路由 |

AI 助手使用 DashScope Java SDK 2.22.4。默认意图模型为 `qwen-plus`，语音识别为 `paraformer-realtime-v2`，语音合成为 `cosyvoice-v2`。模型不可用时 Java 规则仍可处理支持的文字指令。

## 核心问题与解决方案

| 问题 | 实现方式 | 保证的结果 |
|---|---|---|
| 拆库后一次支付涉及订单、券、销量、支付和账本 | trade 编排短 Seata 全局事务，金额与规则保留历史快照 | 成功返回前相关事实完成提交；失败整体回滚 |
| 数据库提交后发送消息失败，或发送后进程退出 | 本地 Outbox、Broker 确认、消费者 Inbox 同事务去重 | 允许重发，避免重复业务效果 |
| TC 结果未知、提交回调暂时不可达 | 保持 UNKNOWN，Trade 持久化明确提交回调并按原 XID 恢复 | 不把模糊状态当作提交，不发布回滚事实 |
| 退款渠道成功但 Worker 崩溃 | 事务外调用、固定渠道幂等键、数据库时钟租约和结果围栏 | 原尝试可重领，避免重复退款与资金冲回 |
| 交易实时性与发现页查询复杂度冲突 | 展示投影、版本／时间栅栏、可续跑全量校准 | 查询可以异步更新，交易仍使用权威状态 |
| 文件调用不能参与数据库事务 | 私有 S3、准备／提交／回滚协议和恢复状态 | 绑定失败可补偿，保留资源权限边界 |
| 多实例实时连接与消息竞争消费冲突 | Inbox 去重 + 签名 Redis 扇出 + 会话权威检查 | 同范围连接可刷新，异店和无权限会话隔离 |

详细说明：[服务与安全](docs/solutions/SERVICE_BOUNDARIES.md) · [交易与资金](docs/solutions/TRANSACTION_CONSISTENCY.md) · [消息与投影](docs/solutions/RELIABLE_EVENTS.md) · [媒体、实时与观测](docs/solutions/PLATFORM_RUNTIME.md)。

## 快速开始

在仓库根目录执行，先准备 JDK 21、Maven 3.9 与 Python 3：

```powershell
java -version
mvn -version
python --version
python -m venv .venv
.venv/Scripts/python.exe -m pip install -r scripts/requirements.txt
mvn -B --no-transfer-progress test
.venv/Scripts/python.exe -m unittest discover -s scripts -p "test_*.py"
```

Windows 使用上面的虚拟环境路径；Linux/macOS 改为 `.venv/bin/python`。测试不等同于启动整套系统；部分集成测试需要显式提供外部环境。

- [文档导航](docs/README.md)：按阅读、开发、部署和运维查找。
- [本地开发](docs/LOCAL_DEVELOPMENT.md)：IDEA、隧道和接口联调。
- [配置参考](docs/CONFIGURATION.md)：变量、Profile 和配置真源。
- [部署指南](docs/DEPLOYMENT.md)：首次搭建与已有环境更新。
- [日常运维](docs/OPERATIONS_RUNBOOK.md)：状态、日志、任务与排障。
- [备份恢复与回滚](docs/BACKUP_RESTORE.md)：影响范围和操作步骤。

测试环境启用文档时，访问 `http://<SERVER_HOST>:18080/doc.html`；`/v3/api-docs/{service}` 按配置聚合九个业务域和语音服务的契约。语音服务还需打开 `VOICE_DOCS_ENABLED`。真实密码、Token、私钥及 `.env` 不进入仓库。

## 验证范围

冻结基线 214 项公开操作已承接，业务验收中无法解释的差异为零；新增的 5 项助手 HTTP 操作与 WebSocket 路由单独维护。交易域增加确认卡表后，九库共 52 张业务表，每张表归属唯一。[验证数据入口](docs/README.md#验证数据)提供原始结果。上述结论属于单机 Mock 测试环境，不代表生产吞吐或高可用能力。

生产化后续包括 TLS/mTLS、多实例与多 Broker、异机加密灾备、真实金融渠道，以及生产数据库在线迁移和切换。
