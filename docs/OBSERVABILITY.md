# 运行观测对齐

2026-11-17阶段20在本期单VM测试版范围内已实现。终验确认十个应用同时具备Boot OpenTelemetry与Prometheus依赖，Prometheus的十应用、Seata和Alertmanager共12个目标全部`UP`；Tempo标签覆盖十应用，Loki覆盖22个要求服务标签且本轮近30分钟2536行应用日志未命中已知密钥、Bearer或原始密码赋值；Grafana保持Prometheus/Loki/Tempo三数据源和11面板。源码20个XXL处理器全部接入`XxlJobTrace`，运行库20个任务均启用、串行有界并至少成功一次，6个业务本地回退与XXL互斥。24个容器0不健康，仍只有Gateway 18080公开。证据见`verification/observability-final.json`；外部告警接收器、TLS、多实例和多Broker高可用属于后续生产化范围。下方“阶段20开发中”或只覆盖首批服务的表述是被本次终验取代的过程记录。

2026-11-16 Grafana运行总览扩展已通过VM验收：新增Seata事务累计状态、消息投递重试/积压日志信号及XXL-JOB任务失败日志信号三块面板，总计11块。消息面板明确是Loki近5分钟信号而非精确RocketMQ队列深度；部署门禁通过Grafana数据源代理实际执行PromQL与两条LogQL，并验证三数据源、10个健康应用、12个抓取目标、SQLite强制重建持久化、只读根和唯一Gateway 18080。首次部署因历史固定Tempo合成Trace已过查询窗口自动回滚，工具改为每轮通过Alloy私有OTLP生成当前无敏感Trace，再按traceId经Grafana Tempo代理等待查询成功，证据只记录Trace摘要；修正后定向部署与持久化复验均通过。

2026-11-16 十个应用、Seata与Alertmanager共12个Prometheus目标已在VM全部`UP`。Seata 2.5.0使用官方compact exporter和私有`9898/metrics`，双资源AT探针后`seata_transaction`实际出现，Prometheus门禁同时绑定其运行镜像、探针证据和PromQL。十个应用的JVM标签完整，公开Actuator为404，仅Gateway 18080公开；Prometheus配置校验、只读根与无端口映射通过。该指标采集子项已实现，阶段20最终状态以上方2026-11-17终验为准。

阶段20整体已实现；十个应用及Seata的指标采集、11面板Grafana内网仪表盘、Alertmanager内网路由、Loki/Alloy集中日志、Tempo/Alloy OTLP、HTTP/OpenFeign/RocketMQ/XXL-JOB观测以及20项调度终验均已闭合。外部通知不作为本期阻塞项。

## 指标边界

- Gateway及identity、merchant、platform、content、product、trade、finance、support、discovery九个业务应用均使用Spring Boot BOM管理的`micrometer-registry-prometheus`；Seata使用其2.5.0内置compact Prometheus exporter。
- 每个服务的管理端口固定为容器网络内`9090`，只暴露`health`与`prometheus`两个Actuator端点；业务端口继续为`8080`。
- 指标附带固定`application`标签。指标只用于运行观测，不能作为库存、金额、权限、订单、券、退款、核销或账本判断依据。
- Gateway宿主机只映射业务端口`18080:8080`。`/actuator/health/readiness`和`/actuator/prometheus`在宿主机入口均必须返回404。
- Prometheus通过Compose内部网络按服务名抓取，不持有数据库、Redis、RocketMQ、S3、服务身份或用户Token。

## Prometheus运行约束

- 使用官方Prometheus 3.14.0镜像，并在真实部署时记录不可变摘要与镜像非root用户。
- 配置与告警规则只读挂载；TSDB使用独立`prometheus-data`卷，保留7天。
- 容器使用只读根文件系统、删除全部Linux capability、启用`no-new-privileges`，不映射任何主机端口。
- 配置上线前必须通过`promtool check config`。当前十个应用、Seata和Alertmanager共12个目标均已在VM验证为`UP`；每个应用目标同时包含JVM指标和正确的应用标签，Seata必须在有限AT探针后存在事务序列。
- 本阶段禁止删除或重建业务数据卷；Prometheus失败只定向回滚Prometheus或相应服务到上一已验证镜像。

## 首批规则

| 规则 | 条件 | 当前范围 |
|---|---|---|
| `RoamlyServiceUnavailable` | 任一Roamly抓取目标连续1分钟不可用 | 规则装载与状态计算 |
| `RoamlyHighServerErrorRate` | 单服务5分钟请求窗口中5xx比例持续超过5%达5分钟 | 规则装载与状态计算 |

当前Alertmanager内网路由已实现，但没有外部通知接收端，因此不能声称人工通知已送达。Loki/Alloy集中日志、Tempo/Alloy OTLP接收基础、Gateway到merchant HTTP链路及Gateway到platform再到identity的OpenFeign链路已实现；消息、任务和其他服务的OpenTelemetry链路与业务指标仍属后续子阶段。

## Grafana边界

- 采用官方Grafana OSS 13.2.2，容器仅加入Compose内部网络，不映射主机端口；外部用户不能绕过Gateway直接访问。
- 匿名访问和自行注册关闭，首次管理密码只在VM生成并以0600环境文件保存，不进入Git、镜像、Compose或验收证据。
- `Roamly Prometheus`数据源固定使用UID `roamly-prometheus`访问内部`http://prometheus:9090`，不可在界面编辑。
- `Roamly Loki`与`Roamly Tempo`数据源分别访问内部日志和Trace后端；Tempo到Loki关联只使用受控服务标签和Trace时间窗口。
- `Roamly Runtime Overview`由文件预置，共11个面板：除服务健康数、活动告警、抓取耗时、HTTP请求率、5xx比例、P95延迟、JVM堆占用和目标状态外，还包含Seata事务状态、消息投递重试/积压日志信号和XXL-JOB任务失败日志信号。
- 仪表盘不使用用户ID、订单ID、Token、幂等键或其他高基数/敏感标签；指标结果只用于观测，不参与业务判断。
- Grafana内置SQLite使用独立`grafana-data`卷；配置和仪表盘只读挂载，容器使用非root用户、只读根文件系统并删除全部Linux capability。
- 关闭启动时的预装插件后台更新，运行时只使用官方镜像内置且随13.2.2固定的Prometheus插件，避免只读根文件系统产生写入错误或运行时漂移。

Grafana已在VM使用固定镜像摘要运行。运行时API确认数据库健康、版本13.2.2、Prometheus/Loki/Tempo三个预置数据源、11个面板和11条查询；Grafana代理实际查询返回10个健康应用、Seata事务序列、消息重试信号、任务失败信号和本轮当前Trace。容器强制重建后SQLite内容保持，最终容器无主机端口、非root且根文件系统只读，只有Gateway继续发布18080。本子项标记“已实现”，证据见`verification/grafana-deployment.json`。

首次运行发现自定义凭据变量名未被Grafana识别，脚本停止容器且未修改其他服务；修正后保留原随机密码并原子迁移为`GF_SECURITY_*`。Grafana 13不再提供旧数据源健康/代理路径，验收改用当前`/api/ds/query`执行真实PromQL。运行中执行管理员CLI会影响插件临时状态，因此恢复流程改为停服务后使用一次性容器；正常启动不执行CLI。最后关闭默认后台插件更新，避免只读镜像目录的写入错误，同时继续使用镜像内置Prometheus插件。

## Alertmanager边界

- 采用官方Alertmanager 0.34.1，单实例使用独立`alertmanager-data`卷、120小时保留和关闭集群监听；容器只加入Compose内网，不映射主机端口。
- Prometheus固定把规则状态发送到`alertmanager:9093`并抓取其自身指标。路由按`alertname + job`分组，等待10秒、组间隔5分钟、重复间隔4小时。
- 当前接收器`roamly-unconfigured-notification`只建立明确的路由终点，不配置邮件、短信、聊天或外部Webhook。因此只能验收告警进入、分组、静默和恢复状态，不能声称人工通知已送达。
- 验收使用明确命名的合成告警，不写业务库、不携带用户、订单、Token或请求正文；测试结束后主动恢复告警并使验证静默过期。
- 配置只读挂载，运行用户必须非root，根文件系统只读，持久状态只进入独立卷。失败只定向停止或回滚Alertmanager，不删除数据卷或重启业务服务。

Alertmanager已在VM使用固定镜像摘要运行。`amtool`配置校验、Prometheus活动目标、六个抓取目标、合成告警活动路由、验证静默跨强制重建持久化、告警恢复、只读/非root和端口隔离均通过。回滚到未配置Alertmanager的上一Prometheus版本时仍有五个应用目标且零活动Alertmanager，恢复后六目标和一个活动Alertmanager恢复；全程未删除卷。最终日志无错误，只有Gateway公开18080。本路由子项标记“已实现”，对外通知仍未实现，证据见`verification/alertmanager-deployment.json`与`verification/prometheus-deployment.json`。

## 集中日志边界

- 采用官方Loki 3.7.8单实例和Alloy 1.20.1；该组合面向当前测试VM，生产高可用和对象存储尚未实现。
- Loki使用TSDB v13与独立`loki-data`文件系统卷，Compactor按168小时执行保留；磁盘容量仍需外部监控，日志不得成为业务事实或业务判断来源。
- Alloy使用`discovery.docker`与`loki.source.docker`，只采集Compose项目`roamly-cloud`，并排除Loki、Alloy自身日志，防止采集反馈循环。
- 首次发现容器时只接纳最近1小时日志，丢弃Docker长期缓存中的旧记录；之后使用Alloy持久化位置继续采集，避免超出7天保留窗口或乱序窗口的旧记录造成写入失败。
- Loki标签只包含固定环境、Compose服务和容器名，不把用户、订单、请求ID、Token、URL参数或正文提升为标签。
- 写入前替换Authorization、密码、Token、Secret、AccessKey和API Key类值；验收使用一次性合成敏感值证明替换生效，但这不替代业务服务持续遵守SLF4J敏感信息规则。
- Alloy以非root用户运行，只读挂载Docker socket并仅加入该socket的宿主机组。即便只读挂载，Docker API读取仍具有容器元数据可见性，因此该采集器只部署在受控测试VM，不能向外部网络开放。
- 两组件使用只读根文件系统、删除全部Linux capability、启用`no-new-privileges`且不发布主机端口；失败只定向回滚日志组件，不删除任何卷或重启业务服务。
- Grafana预置不可编辑的`Roamly Loki`数据源，通过内网`http://loki:3100`查询，管理凭据和日志内容不得写入验收证据。

Loki与Alloy已在VM使用固定镜像摘要运行。官方配置校验、真实标记采集、合成敏感值替换、Loki停止期间的重试恢复、两容器强制重建后的日志保留、跨已验证Git SHA回滚与恢复、只读Docker socket、非root/只读根文件系统和唯一Gateway 18080均通过；稳定窗口没有运行错误。Grafana预置数据源经统一查询接口返回真实日志。本子项标记“已实现”，证据见`verification/loki-deployment.json`与`verification/grafana-deployment.json`。生产高可用、对象存储、断电恢复和异机备份尚未实现。

## Trace接收基础边界

- Tempo采用官方3.1.0单体模式和独立`tempo-data`文件系统卷，仅用于当前测试VM；生产对象存储、高可用和异机备份未实现。
- Tempo 3.1.0会在空闲后端任务队列的默认15秒长轮询到期时把正常的`no jobs found`记录为错误；官方修复尚未进入当前镜像。本环境按官方配置项将`backend_scheduler.job_timeout`设为24小时，避免把空闲状态污染为运行错误，其他错误仍由验收门禁拦截。
- Alloy增加OTLP gRPC 4317与HTTP 4318内网接收，经过批处理后用OTLP gRPC写入Tempo；这些端口不映射宿主机。
- 合成Trace固定使用`roamly-verification`服务名，不包含用户、Token、请求正文、业务ID或密钥，只证明采集通道，不表示业务服务已经埋点。
- Tempo配置只读挂载，容器必须非root、只读根文件系统、删除全部Linux capability并启用`no-new-privileges`。
- Trace接收基础与十个Java应用接入状态均为“已实现”；Gateway、Feign、RocketMQ和XXL-JOB代表链路已有专项证据，十服务标签覆盖由最终门禁确认。

Tempo与Alloy已在VM使用固定镜像摘要运行。官方配置校验、无敏感属性合成Trace经Alloy写入并由Tempo查询、Tempo强制重建后保留、回退上一已验证SHA再恢复当前SHA、稳定日志零错误、Gateway公开接口200与internal路径404、非root/只读根文件系统和唯一Gateway 18080均通过。Grafana预置不可编辑的`Roamly Tempo`数据源，并经代理搜索返回该合成Trace。本子项与十应用埋点均标记“已实现”，证据见`verification/tempo-deployment.json`、`verification/grafana-deployment.json`与`verification/observability-final.json`；生产高可用、对象存储、断电恢复和异机备份尚未实现。

## HTTP应用链路（首批已实现）

- 首批只接入Gateway与merchant，使用Spring Boot 4.0.8官方`spring-boot-starter-opentelemetry`、Micrometer Observation和OTLP HTTP；不引入OpenTelemetry Java Agent。
- 测试VM采样率固定为100%，仅用于当前验收流量；后续生产配置必须按容量和错误保留策略调整。
- W3C `traceparent`是唯一主动产生的传播格式；资源属性只包含固定服务名与`deployment.environment=test`，禁止用户、Token、手机号、请求正文、订单号和幂等键进入资源属性。
- Boot starter附带的OTLP指标与日志导出显式关闭，指标继续只进入Prometheus，日志继续只由Alloy采集容器标准输出，避免重复采集或默认连接本机4318。
- 真实验收使用公开`GET /api/v1/cities`，要求同一外部Trace ID中同时存在Gateway与merchant服务Span，且公开响应仍与既有基线一致。
- VM使用`e278a40`完成Gateway与merchant全量既有部署回归和严格日志门禁。公开城市接口保持原响应，指定W3C Trace ID在Tempo中保持不变，并包含两个服务共4个Span；业务响应正文未被捕获，受限属性检查为空，Prometheus六目标和唯一18080主机端口保持正常。
- 本首批子项状态为“已实现”，证据见`verification/http-tracing.json`；identity与platform的OpenFeign传播已在后续子项验收，trade、RocketMQ和XXL-JOB传播尚未接入或验收。

## OpenFeign应用链路（已实现）

- identity与platform使用和Gateway、merchant相同的Boot OpenTelemetry starter、OTLP HTTP端点、W3C传播及测试100%采样；OTLP指标和日志导出继续关闭。
- `roamly-clients`加入Cloud BOM管理的Feign Micrometer 13.6.1。它只在调用服务提供ObservationRegistry时创建客户端观测，不改变签名拦截器、服务身份、超时、负载均衡或业务错误处理。
- Feign观测层在请求拦截器之后生成客户端Span，因此服务证明固定签名W3C Trace ID与采样标志，允许同一Trace内父Span ID由观测层重建；调用身份、路径、查询、请求ID、外部Authorization、事务XID、幂等键和正文摘要继续全部受签名保护。
- 验收路径使用公开管理员审计查询：Gateway进入platform，platform用现有签名OpenFeign权威查询identity；同一Trace必须存在三服务及Gateway→platform、platform→identity父子边。
- VM以`d0215f8`完成identity、platform、merchant与trade共享服务证明协议对齐。identity注册、会话和错误码，platform审计/媒体，merchant全域以及trade消费资格回归均通过；公开审计查询继续返回原分页响应。
- 指定W3C Trace ID在Tempo中包含三服务共10个Span，并存在Gateway→platform与platform→identity两条父子边。受限属性、测试用户名、Token和测试展示名均未进入Trace；Prometheus六目标为`UP`，相关组件近两分钟无导出错误，主机仍只发布Gateway 18080。
- 本子项标记“已实现”，证据见`verification/feign-tracing.json`。RocketMQ与XXL-JOB上下文传播、生产采样策略及其他服务接入仍未实现。

## 验收

本地必须通过五模块依赖树、相关模块测试与聚合打包，并检查Python部署脚本语法和Prometheus YAML。VM必须验证配置、五目标采集、JVM应用标签查询、告警规则运行时装载、外部Actuator隔离、只读根文件系统、无额外发布端口和现有业务健康。真实证据写入`docs/verification/prometheus-deployment.json`；只有该证据生成并与当前SHA一致后，指标子项才可标记“已实现”。

VM最终验收已完成：五个服务镜像来自`845eebc`，Prometheus部署与规则验收来自`7352504`；五个目标全部`UP`，`jvm_info`包含五个正确应用标签，两条告警规则已由运行时API返回。`/actuator/health/readiness`与`/actuator/prometheus`从Gateway公网入口均为404；Prometheus容器无主机端口、使用非root用户`nobody`、只读根文件系统和独立7天TSDB卷。只有Gateway继续发布18080。本指标子项标记“已实现”，证据见`verification/prometheus-deployment.json`。

## identity审计RocketMQ传播（已实现）

identity在异步Outbox派发时创建publish roamly-domain-event PRODUCER Span，将配置的W3C文本上下文写入RocketMQ用户属性。platform从同一消息属性提取远程父上下文并创建process roamly-domain-event CONSUMER Span；Span只使用消息系统、固定物理Topic和固定操作类型三个低基数字段，不记录eventId、管理员ID、用户名、Token、消息正文或异常消息。

该链路保留原Outbox、Broker确认、重试、死信、Inbox去重和审计事实事务。DomainEvent.traceId继续作为既有业务关联字段，不被重新解释为W3C上下文。由于原HTTP Span上下文没有持久化到Outbox，异步发布通常开启新的Trace；计划验收的是生产Span到消费Span的父子关系，不是HTTP→Outbox→RocketMQ的连续Trace。本地实现、测试以及VM真实消息与Tempo联合验收均已通过；merchant消息和trade传播未实现，XXL-JOB任务Trace见下一节。


RocketMQ父子Span最终验收使用9a246c9的identity与platform镜像。真实管理员登录完成Outbox确认、Broker投递、platform Inbox和审计事实，并在Tempo形成identity生产Span到platform消费Span的直接父子边；Trace未包含受限属性、测试用户名、展示名、Token或eventId。Prometheus目标、近三分钟错误门禁和唯一Gateway 18080端口均通过。首次运行暴露的消费者身份白名单偏差已修复，8条故障窗口消息按原eventId恢复且重复投递去重通过。证据见verification/rocketmq-tracing.json和verification/platform-audit-recovery.json；HTTP到Outbox连续仍明确为false。

## XXL-JOB任务Trace（已实现）

- identity、platform和merchant现有五个Bean任务统一通过`XxlJobTrace`建立`execute <handler>`内部Span；任务业务处理、调度结果、重试和数据库事实保持不变。
- XXL-JOB 3.4.2执行器协议没有传入W3C上下文，因此每次处理器调用显式使用新的根Span，不宣称与Admin调度请求构成父子链路。
- Span只记录固定`job.system=xxl-job`和处理器名；不记录任务日志ID、业务ID、事件ID、用户、Token、请求正文、批次统计或凭据。
- 处理器返回保留待重试或媒体删除失败时标记错误状态；未捕获异常同时记录异常并继续按原方式抛给XXL-JOB。
- 本地基础设施32项（7项环境跳过）、clients 15项、identity 70项（23项环境跳过）、merchant 133项和platform 68项（17项环境跳过）均通过。VM运行`286c8b1`的三个服务，五个处理器均在Tempo返回独立根Span；platform媒体任务在SeaweedFS中断时为错误状态，恢复后同一业务流程成功，测试对象和数据库夹具已清理。
- Trace属性只包含`job.system`与`job.name`，受限属性、夹具和凭据均未捕获；Prometheus六目标为`UP`，相关服务和观测组件运行错误为零，主机仍只发布Gateway 18080。本子项标记“已实现”，证据见`verification/xxl-job-tracing.json`。

## merchant到trade内部HTTP链路（已实现）

- trade接入与其他运行服务相同的Spring Boot OpenTelemetry starter、OTLP HTTP、W3C传播和测试环境100%采样；指标与日志仍分别使用Prometheus和Alloy容器日志通道。
- 不修改消费资格接口、服务身份签名、Redis nonce、MySQL查询、公开路由、OpenAPI或Flyway；merchant仍通过原OpenFeign客户端执行权威资格判断，失败时明确503。
- VM验收使用无核销资格的真实消费者点评请求，原403业务结果不变且未写点评事实；同一Trace形成Gateway→merchant、merchant→identity及merchant→trade父子边，测试用户和门店已清理。
- 自动HTTP语义属性可能包含动态URL路径中的业务ID，因此只保证不新增自定义业务ID属性；验收明确检查手机号、昵称、Token、请求正文以及敏感属性键未进入Trace。
- 依赖树确认Boot 4.0.8、Micrometer Tracing 1.6.7和OpenTelemetry 1.55.0；基础设施32项（7项环境跳过）及trade 2项测试、干净聚合打包和内嵌模块完整性均通过。
- VM运行`6297da3`的trade镜像，原消费资格18项回归通过；Tempo返回14个Span，受限属性和凭据为空，Prometheus六目标、六个相关组件运行错误和唯一18080端口通过。本子项标记“已实现”，证据见`verification/trade-tracing.json`。

## merchant实时RocketMQ传播（已实现）

- merchant复用`RocketMqEventTransport`创建`publish roamly-realtime-event`生产Span并将W3C上下文写入消息属性；platform实时消费者提取该上下文并创建`process roamly-realtime-event`消费Span。
- 只记录消息系统、固定物理Topic和操作类型，不记录eventId、申请ID、管理员ID、幂等键、拒绝原因、Token或正文。
- 既有Outbox确认、Broker重试、Inbox去重、Redis跨实例扇出、SSE和死信规则不变。基础设施32项（7项环境跳过）、clients 15项、merchant 133项和platform 68项（17项环境跳过）通过，干净聚合打包和两个应用JAR内嵌模块完整性通过。
- VM运行`5b87acb`的merchant和platform，真实申请驳回保持`REJECTED`版本2，Outbox一次确认且Inbox恰好一条；Tempo返回任务根Span、发布Span和消费Span共5个，并存在merchant→platform父子边。受限属性、夹具和凭据为空，Prometheus六目标、相关组件运行错误和唯一18080端口通过，测试商户业务行已清理，认证审计夹具按既有不可变事实规则保留。本子项标记“已实现”，证据见`verification/merchant-rocketmq-tracing.json`；HTTP到Outbox连续Trace仍明确为false。

## content观测状态

最新`6865a59`的content镜像继续启用Boot OpenTelemetry starter、W3C传播、OTLP HTTP端点、Actuator健康与Prometheus指标端点。Prometheus以`e8c0c79`纳入固定抓取，业务部署后复验六个应用目标和Alertmanager共七个目标全部`UP`；公开Actuator仍为404，content容器只读且无主机端口，只有Gateway公开18080。content指标接入标记“已实现”，证据见`verification/prometheus-deployment.json`与`content-tracing.json`。

content链路验收使用真实消费者会话调用`GET /api/v1/sections?followedOnly=true`，保留`200/OK`空关注列表业务结果且不写content事实。同一W3C Trace包含Gateway→content和content→identity两条父子边、三个服务共10个Span；手机号、昵称、Token、正文和受限属性键均未捕获。七个监控目标全部`UP`，Gateway、content、identity、Alloy和Tempo近四分钟运行错误为零，只有Gateway公开18080。本链路标记“已实现”，证据见`verification/content-tracing.json`。

## support审计任务观测（处理器接入已实现）

`supportAuditDelivery`复用`XxlJobTrace`创建固定名称的任务根Span，沿用既有低基数字段，不记录事件ID、工单ID、审计载荷或凭据。保留事件会同时向XXL-JOB报告失败并把Span标为错误；真实XXL-JOB成功、platform中断失败和恢复日志已验证。当前证据未单独查询Tempo中的该任务Span，因此不把本子项描述为Tempo查询验收完成。

## product审计任务观测（处理器接入已实现）

`productAuditDelivery`复用相同`XxlJobTrace`封装，成功批次和含保留事件的失败批次分别写调度结果与Span状态，只记录固定任务名和调度系统，不记录商品ID、eventId、审计载荷或RocketMQ凭据。VM已验证真实成功与Broker中断失败任务日志；当前证据未单独查询Tempo中的Span，因此不宣称Tempo专项验收完成。
