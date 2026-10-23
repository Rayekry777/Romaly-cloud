# 依赖兼容性验收

2026-09-18。Java 21、Maven 3.9.11；以仓库 POM 和实际依赖树为准。

| 组件 | 选择 | 验证范围 |
|---|---|---|
| Spring Boot / Framework | 4.0.8 / 7.0.9 | 实际 Tomcat 启动与 HTTP 测试通过 |
| Spring Cloud | 2025.1.3 | 官方 BOM 解析通过；Nacos负载均衡、签名OpenFeign业务调用与W3C父子Span已真实运行验证 |
| Spring Cloud Alibaba | 2025.1.0.0 | Nacos真实注册、鉴权、Gateway LB及重启恢复通过；BOM解析Seata Client 2.5.0，匹配服务端Java21/DB/Nacos运行、双资源探针及trade/product真实下单提交/回滚；Sentinel待完成 |
| Jackson | Boot 管理的 Jackson 3，兼容依赖保留 Jackson 2 | 请求 record 反序列化、校验错误及 OpenAPI 序列化通过 |
| Sa-Token | 1.46.0，Boot 4 starter | identity真实Redis会话、注册签发、注销和非法Bearer通过；完整三域集成待验证 |
| Springdoc / Knife4j | 3.0.3 / 5.2.1 纯 UI | `/v3/api-docs`、全部引用、`/doc.html`、swagger-config 通过；其他 UI 返回 404 |
| MyBatis-Plus | 3.5.17，Boot 4 starter | identity真实注册事务写user与user_profile、条件查询及主键回填通过 |
| RocketMQ / Seata | RocketMQ client 5.3.1 / Seata Client与Server 2.5.0 | RocketMQ真实生产消费、去重、死信及受限重放通过；Seata Java21独立DB、Nacos、重启、双资源AT提交/SQL失败/超时回滚、结果适配及trade/product真实下单分支通过 |
| Flyway / MySQL driver | 11.14.1 / 9.7.0 | 9库真实迁移、重复校验、51表字段索引与隔离权限通过；测试VM固定MySQL 8.4.11摘要，异常重启后的只读导出、新恢复卷导入及业务回归通过；Flyway仍提示最新验证MySQL为8.1 |
| Redisson / XXL-JOB | 3.52.0 / 3.4.2 | Redisson用户商品锁已通过VM并发下单与末库存单赢家验收；XXL-JOB Admin已在Java21、独立MySQL、非root只读内网容器中运行并完成重建，platform媒体清理、identity审计Outbox和merchant实时Outbox任务已完成真实故障恢复验证 |
| S3对象存储 | SeaweedFS 4.47 | 固定镜像摘要、私有桶、最小凭据、Put/Get/Delete、容器重建持久化及platform标准AWS SDK业务接入已通过VM验收 |
| 指标与仪表盘 | Prometheus 3.14.0 / Grafana OSS 13.2.2 | Prometheus六个应用目标与Alertmanager目标、JVM标签和告警规则已真实验收；Grafana采用当前受支持13.2主线，内网指标、日志、追踪数据源、八面板预置、重建持久化、回滚恢复和端口隔离已在VM通过 |
| 告警路由 | Alertmanager 0.34.1 | 采用官方当前稳定版本；内网单实例、Prometheus活动连接、分组路由、合成告警、静默持久化和回滚恢复已通过VM；外部通知渠道未配置 |
| 集中日志 | Loki 3.7.8 / Alloy 1.20.1 | 采用官方当前稳定版本；单实例TSDB文件系统、7天保留、Docker发现过滤、低基数标签、写入前脱敏、故障恢复、重建持久化和Grafana统一查询已在VM通过；生产高可用未实现 |
| Trace接收基础 | Tempo 3.1.0 / Alloy 1.20.1 | 采用官方当前稳定版本；Tempo单体文件系统、Alloy OTLP接收/导出、合成Trace查询、重建持久化、跨SHA回滚及Grafana代理搜索已在VM通过；Gateway/merchant首条应用Trace也已接入 |
| Java Trace桥接 | Spring Boot 4.0.8 OpenTelemetry starter / Micrometer Tracing 1.6.7 / OpenTelemetry SDK 1.55.0 | 使用Boot BOM管理的Micrometer Tracing、OpenTelemetry API/SDK与OTLP HTTP exporter；HTTP、OpenFeign、identity审计RocketMQ、merchant实时RocketMQ、五个XXL-JOB任务及merchant→trade父子Trace已验收；不使用额外Java Agent |
| OpenFeign Trace桥接 | OpenFeign Micrometer 13.6.1 | 使用Spring Cloud BOM版本，为具备ObservationRegistry的内部Feign调用创建客户端Span并传播W3C上下文；Gateway→platform→identity真实链路及服务签名兼容已在VM验收 |
| OTLP HTTP运行时 | OkHttp 5.2.1 / Okio 3.16.1 | OTel 1.55 exporter解析OkHttp 5.2.1；显式对齐其要求的Okio 3.16.1，覆盖RocketMQ 5.3.1传递的3.4.0；消息测试及真实Trace导出均已通过 |

## 依据与取舍

- [Spring Cloud 官方版本说明](https://spring.io/projects/spring-cloud#overview)：Cloud 2025.1 对应 Boot 4.0；补丁版本锁定在父 POM。
- [Alibaba 发布说明](https://github.com/alibaba/spring-cloud-alibaba/releases)：采用 2025.1.0.0 BOM，不手工混配其事务、注册和消息客户端版本。
- [Springdoc 兼容说明](https://springdoc.org/)：Boot 4 使用 Springdoc 3。
- [MyBatis-Plus 安装说明](https://baomidou.com/getting-started/install/)：使用独立 Boot 4 starter。
- [XXL-JOB官方发布记录](https://github.com/xuxueli/xxl-job/releases)：采用当前3.4.2，执行器只开放Compose内网端口并使用共享访问令牌。
- [Loki官方发布记录](https://github.com/grafana/loki/releases)：采用当前稳定3.7.8；测试VM使用单实例文件系统，生产高可用仍需对象存储。
- [Alloy官方发布记录](https://github.com/grafana/alloy/releases)：采用当前稳定1.20.1；按官方推荐使用`loki.source.docker`，不使用可能阻塞Docker守护进程的Loki Docker logging driver。
- [Tempo官方发布记录](https://github.com/grafana/tempo/releases)：采用当前稳定3.1.0；测试VM使用无需Kafka的单体模式，生产微服务模式和对象存储不在当前子项。该版本空闲后端任务轮询存在官方已修复但尚未发版的错误级日志，本环境使用公开配置项将任务长轮询延长为24小时，且保留其他错误的严格门禁。
- Knife4j 使用纯静态 UI 资源，不加载 Boot 3 自动配置；swagger-config 由验证应用显式提供。
- 固定可复现版本不等于永远追随最新版本；升级必须重跑以下运行时验收。
- 原计划MinIO社区版在2026-04-25归档，且归档后安全修复仅进入商业产品，不再作为“主流维护版本”引入；SeaweedFS保持标准S3边界，避免业务代码绑定其管理API。

## 可复现验证

```powershell
mvn -B -pl verification/boot4-probe -am test compile
mvn -B -pl verification/boot4-probe -am dependency:tree
mvn -B -pl verification/boot4-probe -am -Pinfrastructure-dependencies dependency:tree
```

基础 HTTP 测试 3 项通过。探针不实现业务能力，不作为阶段 3 全部完成的依据；基础设施 profile 仅代表引入依赖，不代表集成通过。运行输出位于各模块 target，未提交到 Git。

2026-09-19：gateway和identity引入2025.1.0.0 Nacos discovery starter，解析客户端3.1.1；依赖树和原HTTP/Redis运行测试通过。服务端3.1.1在Java21健康运行，官方配置目录及JNI临时目录差异已实测解决；实际Boot4服务注册另验收。

7cf6a39的Boot4 Gateway/identity已在VM使用Nacos3.1.1完成真实注册、LB转发、22项业务回归和重启自动重注册；详细证据见NACOS_ALIGNMENT.md。

内部客户端新增独立roamly-clients及一次性probe，Cloud BOM解析OpenFeign5.0.3/Feign13.6.1，真实HTTP请求签名、Jackson3 record解码、503和超时不重试验证通过。Swagger注解显式2.2.47与现有Springdoc一致；VM Nacos调用待验证。


Platform审计查询沿用已核验Boot4/Cloud/Alibaba/Springdoc/Knife4j版本，引入Boot BOM的JDBC Starter（替代本子项不需要的MyBatis/Sa-Token/Redis），dependency:tree与5项真实运行测试通过；HTTP/JSON、Feign编解码器、Flyway V2和文档UI均实测，真实Nacos服务调用待VM验收。

56a77af平台VM验收完成：Boot4 JDBC/Flyway、Nacos注册、OpenFeign调用真实identity、Jackson与Knife4j/OpenAPI通过。未新增版本覆盖。TIMESTAMP会话和locale差异通过配置/类型映射对齐解决，不归因为BOM冲突；Seata/RocketMQ完整集成仍待验收。

审计命令DTO增加jakarta.validation-api，由现有Boot BOM解析（无版本覆盖）；仅共享约束与record，不共享业务Entity。平台复用JDBC/Flyway与签名组件，不新增中间件依赖。实际依赖树/运行/Feign验收见AUDIT_INGESTION.md。

f01e1f0已通过真实Nacos/Feign签名JSON编解码，validation-api解析3.1.1；旧查询和文档回归通过，无新中间件或版本冲突。

identity审计生产端复用roamly-clients及既有Cloud/OpenFeign BOM，未覆盖版本。真实identity启动/运行测试与Feign测试通过，依赖树和编译通过；新增JdbcOutbox限定领取保留原无过滤API，8项原基础设施测试及本域隔离领取测试通过。

0e95a8f两服务实际启动、生产密钥签名、Nacos/Feign投递及中断恢复已通过；未引入版本覆盖，Broker/Seata/XXL-JOB完整集成仍未验收。

2026-09-26：roamly-infrastructure 引入 Alibaba BOM 解析的 `org.apache.rocketmq:rocketmq-client:5.3.1`。新增 RocketMqEventTransport 和 OutboxDispatcher，dependency:tree、compile 与 4 项协议/确认/重试单元测试通过；未启动 Broker、未接 identity 业务发布器，不能标记 RocketMQ 运行集成完成。


2026-09-26 Broker基础运行补充：官方5.3.1发布ZIP SHA512验证通过，以已有固定摘要Java21镜像运行。真实CLI发送、查询和重建持久化通过，不代表Boot4应用已使用Broker。实测Topic禁止句点，原计划逻辑名称需映射为连字符物理名称；mqadmin异常可能退出码0，部署脚本增加Java异常识别。详见ROCKETMQ_ALIGNMENT.md。没有新增或覆盖Maven版本，本子阶段不重复未变化的依赖树验证。


ACL 2.0子项开发中：新增独立rocketmq-probe模块，只用于有限VM验收。ACL和tools显式5.3.1与Alibaba管理的client一致；dependency:tree实解client/common/remoting/tools/srvutil/acl均5.3.1、proto2.0.3、Jackson3.1.5、SLF4J2.0.18，无RocketMQ混版。6项传输测试、compile与package通过，真实客户端认证/授权与序列化待VM验收。低层DefaultMQPullConsumer仅用于无业务副作用的读权限探针（官方已弃用API），不作为后续生产消费实现选型。

ACL真实客户端发现：官方AclInfo.of为多个资源复用同一actions/sourceIps集合，在当前Fastjson序列化组合产生Broker无法解析的$ref结构（code=1）。探针改为每条权限独立集合，不改BOM、不放宽Broker解析，不改变权限；package通过，VM复验待执行。

2026-10-19指标基础：gateway、identity、merchant、platform和trade仅声明无版本号的`io.micrometer:micrometer-registry-prometheus`，由Spring Boot 4.0.8依赖管理统一解析为1.16.7。五模块聚合`dependency:tree`成功且没有Micrometer版本覆盖。Prometheus服务端选用官方当前稳定3.14.0；服务端版本不进入Maven依赖图，镜像摘要和真实抓取结果在VM验收时记录。

2026-10-19 RocketMQ Trace子项：roamly-infrastructure只新增无版本号的io.opentelemetry:opentelemetry-api，由Spring Boot 4.0.8 BOM统一解析1.55.0，与运行服务现有OpenTelemetry SDK一致，不新增Java Agent或另一套SDK。依赖树确认API与SDK均为1.55.0、Micrometer Tracing为1.6.7；infrastructure、identity和platform聚合测试、编译及VM生产消费父子Span均已通过。


RocketMQ Trace VM结果：9a246c9的identity和platform在现有RocketMQ 5.3.1、OpenTelemetry 1.55.0、Micrometer Tracing 1.6.7与Tempo 3.1.0组合上完成真实生产消费父子Span、业务事实和重复投递验证，没有新增版本覆盖。HTTP跨Outbox、XXL-JOB及其他业务消息传播仍未验证。

## 2026-10-19 content首个运行切片

content复用父BOM的Spring Boot 4.0.8、Spring Cloud 2025.1.3、Alibaba 2025.1.0.0、MyBatis-Plus 3.5.17、Springdoc 3.0.3与Knife4j UI 5.2.1，没有新增版本覆盖。依赖树通过；infrastructure 32项（7项需显式数据库环境而跳过）、clients 15项、content 7项和干净聚合打包通过。VM已验证MySQL 8.4上的Flyway V1至V3、Nacos 3.1.1注册、OpenFeign消费者会话、实际OpenAPI与Knife4j运行兼容。OpenTelemetry starter已启用，但content的Tempo父子链路和Prometheus固定抓取尚未单独验收。

## 2026-10-23 finance运行基线

finance复用父BOM的Spring Boot 4.0.8、Spring Cloud 2025.1.3、Alibaba 2025.1.0.0、MyBatis-Plus 3.5.17、Springdoc 3.0.3与Knife4j UI 5.2.1，没有新增版本覆盖。依赖树确认Alibaba Starter解析Seata Client 2.5.0。3项本地运行契约测试和VM上的MySQL 8.4/Flyway V1-V2、Nacos 3.1.1、实际OpenAPI/Knife4j、Actuator均通过；Seata业务分支尚未接入，不能由配置存在推断支付全局事务已完成。
