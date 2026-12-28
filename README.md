# Roamly Cloud

微服务通过网关为三个客户端提供业务接口，支持独立部署、服务观测和故障定位。

[单体后端](https://github.com/Rayekry777/Roamly) · [消费者小程序](https://github.com/Rayekry777/Roamly-miniapp) · [商户小程序](https://github.com/Rayekry777/Roamly-merchant-miniapp) · [管理端](https://github.com/Rayekry777/Roamly-admin-web)

## 功能演示

网关接入管理端后，可查看主机负载、容器状态、模型用量和告警。容器与配置入口仅关联 Roamly。

<img src="docs/screenshots/cloud.png" alt="微服务运行健康" width="1080">

截图采自管理端连接微服务开发环境时的实际页面。统计值随时间变化。

## 联调基线

消费者采用微信登录。单体和微服务各自内置 AgentScope Java，语音核心清单为 [2026.12.28.13](docs/voice-core.json)。主角色与轻量角色使用 `deepseek-v4.1-flash-1214`，免费资格需按环境单独核实。

两套后端此前分别完成 [120 组开发场景](docs/assistant-cases.json)的分批验证。更换模型后定向复测了下单追问、预览和轻量问答。正式发布仍受[质量门禁](docs/ASSISTANT_V2.md)约束。

**新虚拟机部署**　[Ubuntu 首装与验收](docs/FRESH_VM.md)提供离线制包、安装、环境切换和验证命令。用已锁定的 25 个 Roamly 服务镜像和开发样本，在新机执行 `bash deploy/install.sh "$PWD/dev.local.yaml"`。已通过隔离渲染及现有环境只读核对，尚未在空白机执行首装。

[微信订阅配置与联调](docs/WECHAT_SUBSCRIPTIONS.md) · [微信登录、助手核验与存储管理](docs/AGENT_STORAGE.md) · 消费者仅使用微信登录。升级已有开发库前请先阅读增量迁移步骤。

**独立管理与 AI 配置**　使用本环境管理员账号。文本模型由百炼控制免费额度，本地只记录调用与返回的 Token。微服务复用 Prometheus、Alertmanager、Grafana、Loki、Tempo 与 Alloy。参见[开发契约](BACKEND_DEVELOPMENT.md)、[助手部署](docs/VOICE_ASSISTANT.md)和[数据库迁移](DATABASE_SCHEMA.md)。

Roamly Cloud 是面向本地生活场景的 Java 微服务后端，连接消费者、商户与平台管理端。消费者可以发现门店、购买团购券、发布社区内容并发起售后；商户管理门店、员工、商品和核销；平台管理入驻审核、商品审核、资金结算与客服。

项目由 Roamly 单体等价拆分而来，保留既有接口、权限、交易状态机和金额规则。当前交付是**单机部署、Mock 支付／退款／结算渠道的测试版**，适合学习、演示和集成验证。

## AI 语音助手

首页精选按城市、时段和已授权偏好从平台门店中最多选两家，不调用大模型。新版小程序可在门店、套餐、订单和券页继续对话，按店接收文字和卡片，随时打断或断线续读。同一环境、同一账号可在另一台设备打开历史会话。历史卡片只供回看，购买与取消仍须本人点击本轮有效确认卡。详见[逐店输出与跨设备续聊](docs/VOICE_ASSISTANT.md#逐店输出与跨设备续聊)。

在消费者小程序里问“最近天气推荐吃什么”，再补充“两人共 100 元，不吃辣”。`roamly-voice` 根据已发布的策略选择 DeepSeek 主角色或轻量角色，结合会话条件、个人偏好与平台数据回答。查到天气或路线时附依据。记忆和门店收藏由 `roamly-identity` 管理。

**默认不发起外部调用。** 开启助手但未核实免费额度时，仅提供基础查询。模型和地图、语音能力需分别核实。基础模式暂停助手交易，仍可查看本人订单、券包及原操作结果。

主角色可用且交易权限开启时，明确购买或取消请求先生成有效期 120 秒的预览。用户点击当前确认卡后，`roamly-trade` 重新核验身份、报价和助手授权版本。说“算了”可撤回提议，支付仍在订单页手动发起。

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
| AI 助手 | 首页精选、跨页问答、逐店流式推荐、打断与续读、跨设备历史、语音转写与播报、交易预览与回查 |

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
  VO -->|"校验消费者、读写偏好"| ID
  ID -->|"有效核销摘要"| TR
  VO -->|"只读查询"| DI & ME & CO & PR
  VO -->|"本人摘要、提议与撤回"| TR
  VO -.->|"已核实免费能力"| AI["DeepSeek 与语音、高德天气与路线"]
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
| roamly-gateway | 206 项保留基线、17 项微信与存储操作、14 项别名、26 项助手 HTTP 操作、19 项 AI 管理操作、3 项告警操作及独立的 WebSocket 升级路由，负责请求头清理、限流和测试文档聚合 |
| roamly-identity | 消费者、资料、助手记忆与收藏、本人会话历史、管理员 |
| roamly-merchant | 商户身份、入驻、员工、门店、地域、分类与点评 |
| roamly-platform | 媒体元数据、对象访问、操作审计和实时连接 |
| roamly-content | 社区内容与互动关系 |
| roamly-product | 商品主数据、套餐适用人数与口味、规则、库存和销量 |
| roamly-trade | 订单、用户券、二维码、核销和确认卡。V7 建表，V8 增加助手授权版本 |
| roamly-voice | 首页精选、对话、事件流、工具调用和音频通道。使用 Redis，无独立 MySQL 库 |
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

AI 助手使用 Java HTTP Client 对接百炼兼容接口。主角色负责多步工具调用，轻量角色处理简单问答和偏好提取。两者使用 `deepseek-v4.1-flash-1214`，按本环境统计用量。DashScope Java SDK 2.22.4 提供 `paraformer-realtime-v2` 识别和 `cosyvoice-v2` 播报。高德天气、路线与音频均可独立关闭。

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

五个项目位于同一父目录时，在微服务仓库运行 `python scripts/verify_workspace.py`。它会核对 271 项公开操作、14 项网关别名、语音核心、模型、120 组场景、服务清单及截图引用。此检查无需密钥或网络，不能代替运行时验收。

[原验证数据](docs/README.md#验证数据)记录了冻结的 214 项公开操作与早期九库清单，适用于当时的单机 Mock 环境。现已退役 8 项消费者操作。新增的 17 项微信与存储操作、26 项助手 HTTP 操作、19 项 AI 管理操作、3 项告警操作和 WebSocket 升级路由单独维护，记忆、历史会话（identity V5）、套餐属性与交易授权字段按[助手迁移与验收说明](docs/VOICE_ASSISTANT.md)核对。

生产化后续包括 TLS/mTLS、多实例与多 Broker、异机加密灾备、真实金融渠道，以及生产数据库在线迁移和切换。
