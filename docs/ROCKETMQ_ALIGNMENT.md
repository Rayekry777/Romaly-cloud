# RocketMQ基础部署与ACL（已实现；业务接入开发中）

本子阶段已验证官方5.3.1 NameServer/Broker的启动、内部路由、发送查询、ACL与重建后持久化；并完成identity管理员审计 Outbox 的真实RocketMQ生产、Broker故障恢复及platform Inbox幂等消费。identity当前不走HTTP主通道；不启动通用业务Outbox发布器，其他领域事件仍未接入。无业务HTTP/OpenAPI或Flyway变化。

使用与现有5.3.1客户端相同版本的Apache官方发布ZIP，核验官方SHA512后提取到忽略的.runtime目录，以已有固定摘要的Microsoft Java21镜像构建并按Git SHA标记。镜像加速站停滞及官方Registry EOF后采用此方式，不修改Docker配置。broker为单机测试实例，SYNC_FLUSH仅提供本机刷盘确认，不代表多副本高可用。各服务只连接Compose内网，不发布端口；当前内网测试已配置Broker ACL 2.0；identity生产账号仅允许发布domain-event，其他业务生产消费仍须按各自Topic/Group契约接入。

官方依据：
- https://archive.apache.org/dist/rocketmq/5.3.1/rocketmq-all-5.3.1-bin-release.zip.sha512
- https://github.com/apache/rocketmq/tree/rocketmq-all-5.3.1/distribution
- https://github.com/apache/rocketmq/blob/rocketmq-all-5.3.1/tools/src/main/java/org/apache/rocketmq/tools/command/message/SendMessageCommand.java
- https://github.com/apache/rocketmq/blob/rocketmq-all-5.3.1/tools/src/main/java/org/apache/rocketmq/tools/command/message/QueryMsgByKeySubCommand.java

测试环境限制：NameServer容器384MiB/Broker容器1GiB；显式Java堆及直接内存上限，避免官方默认8GiB堆。独立rocketmq-store与日志卷；禁止删除数据卷或覆盖core/.env。自动建Topic和订阅组关闭；当前已显式创建roamly-verification与roamly-domain-event，并注册验证组和platform审计组。其余计划Topic待权限与消费者语义就绪后分别创建，延迟/重试/死信尚未验收。

健康检查只探测本地监听；发布验收另查实际集群注册、Topic路由、SEND_OK、消息查询和容器重建后的旧消息。首次部署没有前一已验证MQ版本，失败停止新增两容器并保留卷；后续失败定向恢复旧MQ镜像及配置，不操作应用容器。

首次实测发现端口就绪早于异步注册，部署和重建验收增加最多60秒的真实集群注册等待。首次失败停止时默认10秒宽限不足，Broker退出137但OOMKilled=false；两容器改为90秒正常退出宽限，后续恢复仍需实际消息验证。

实际客户端拒绝Topic中的句点（允许字符为`[%|a-zA-Z0-9_-]`），而mqadmin异常时可能仍返回退出码0。部署脚本同时检查Java异常并要求真实业务结果；此前只凭退出码的Topic创建结果不作为验收证据。测试使用`roamly-verification`。

业务接入采用以下逻辑名称到物理Topic的固定映射（已加入适配器；identity管理员审计已完成真实Broker生产验收）：

| 原计划及已有Outbox逻辑名称 | Broker物理Topic |
|---|---|
| roamly.domain-event | roamly-domain-event |
| roamly.order-delay | roamly-order-delay |
| roamly.refund-execution | roamly-refund-execution |
| roamly.realtime-event | roamly-realtime-event |
| roamly.dead-letter | roamly-dead-letter |

旧Outbox事实不改写；每个业务发布器正式启用前必须验证真实发送。identity管理员审计已完成真实发送与Broker不可用重试验证；其他业务适配器仍需真实运行验收。

## ACL 2.0与真实客户端子项（开发中）

采用5.3.1官方发布包的DefaultAuthenticationProvider/DefaultAuthorizationProvider、本地元数据Provider和Stateless策略；开启authenticationEnabled及authorizationEnabled，两类白名单均为空。官方源站访问本轮出现SSL EOF，因此以此前SHA512核验的官方固定版本JAR API/字节码确认配置字段、管理API及签名方式，不根据其他版本示例猜测。AuthConfig的初始化用户不会随BrokerStartup常规配置打印；验收额外扫描真实日志中的原始密钥。

| 账号 | 权限 | 凭据持有者 |
|---|---|---|
| roamly-mq-admin | Super，建用户/ACL/Topic/组 | 受限运维工具和有限bootstrap探针 |
| roamly-mq-internal | Super，官方Broker内部客户端 | Broker |
| roamly-verification-producer | 仅Topic:roamly-domain-event的Pub | 发送验收探针 |
| roamly-identity-audit | 仅Topic:roamly-domain-event的Pub | identity管理员审计生产器 |
| roamly-product-audit | 仅Topic:roamly-domain-event的Pub | product操作审计生产器 |
| roamly-trade-audit | 仅Topic:roamly-domain-event的Pub | trade操作审计生产器 |
| roamly-trade-order-delay-producer | 仅Topic:roamly-order-delay的Pub | trade延迟关单发布器 |
| roamly-trade-order-delay-consumer | 仅Topic:roamly-order-delay及Group:roamly-trade-order-delay-consumer的Sub | trade延迟关单消费者 |
| roamly-verification-consumer | 仅Topic:roamly-domain-event及Group:roamly-verification-consumer的Sub | 消费验收探针 |
| roamly-platform-audit | 仅Topic:roamly-domain-event及Group:roamly-platform-audit的Sub | platform管理员审计消费者 |
| roamly-platform-dead-letter | 仅Topic:roamly-dead-letter的Pub | platform审计失败死信生产器 |
| roamly-discovery-dead-letter | 仅Topic:roamly-dead-letter的Pub | discovery商品/门店投影失败死信生产器（真实ACL已验收） |
| roamly-dead-letter-replayer | 只读dead-letter及自身Group，只写domain-event | 受限人工重放工具 |

不使用IP白名单绕过认证。NameServer仍只依赖Compose网络隔离，本子项不宣称其客户端鉴权或TLS已实现。五个逻辑Topic可映射，当前创建domain-event、dead-letter与既有verification测试Topic；Broker关闭自动建订阅组，因此验收bootstrap显式注册验证组和platform审计组。共享domain-event同时存在InfrastructureVerification和业务事件，消费者按消息Tag先过滤，再校验完整信封；非目标Tag确认并跳过，目标Tag信封不合法才进入重试。

platform审计死信处理已实现：前三次重新消费仍返回重试；达到上限后使用独立只写账号将原body、event key、原Topic/Tag和脱敏失败类型写入`roamly-dead-letter`。只有死信`SEND_OK`才确认原消息，死信发送失败继续重试。真实ACL与毒消息落死信已在VM验收；人工重放、保留策略和告警仍待实现。

人工重放工具已实现：按event key只读取固定死信Topic，拒绝重复key、未知原Topic/Tag、非`AdminAuditRecorded`或非identity生产者；校验通过后以原body和原eventId写回domain-event。工具无管理权限、无数据库凭据，不修改死信或Inbox记录。真实ACL、首次重放及第二次重复重放均已VM验收，Inbox和审计事实保持各一条；审批、保留、告警和其他事件类型仍待实现。

Discovery商品与门店投影固定死信及受限重放已完成VM验收：`5d15bca`的两个消费组都固定单消息批次和五次重试上限，最终失败保留原body、eventId、Topic/Tag、消费组和脱敏异常类型，只有死信`SEND_OK`后才ACK原消息。129字符门店名的合法事件信封真实产生一条固定死信且没有Inbox/投影成功效果。受限replayer逐项校验原路由、消费组、失败类型、生产服务、聚合、版本、shopId和eventId，动态扫描Broker实际死信队列并以原body/eventId投回domain-event；独立合法夹具重放两次仍只有一条Inbox和一次投影效果。replayer无数据库凭据，应用容器及Discovery镜像不变，临时生产凭据删除，投影夹具清零。证据见`verification/discovery-dead-letter.json`；审批流、保留告警、断电、多Broker和TLS仍未验证。

真实密钥只保存在VM的`rocketmq-security`目录（0700）。主凭据JSON为0600；只读挂载文件为0444，宿主访问仍由0700父目录保护，容器只挂载自身所需文件。所有文件仅首次创建，内容漂移拒绝覆盖；真实密钥不进入镜像、命令行、Git、原.env或验收证据。脱敏结构见`deploy/rocketmq-security.example.json`。Broker合并配置只在0600临时文件，授权数据随store卷持久化；RocksDB JNI使用独立64MiB可执行临时目录，其余/tmp保持noexec。

新增有限探针模块，复用实际RocketMqEventTransport并检查完整信封；正常发送读取后，分别检查匿名、错误签名、其他Topic、反向读写、其他组及管理读取均返回NO_PERMISSION。恢复后不重新创建账号/策略，验证权限和旧消息确实来自持久卷。消息业务去重、重试/死信仍不在本子项验收范围。


## 真实验收与运行操作

`92dd3c0`已部署；[部署证据](verification/rocketmq-deployment.json)记录注册与Topic，[恢复证据](verification/rocketmq-runtime.json)记录SEND_OK及相同消息ID、队列和偏移在两容器重建后仍可查询。原6容器ID保持，8容器全部健康；Gateway readiness=200，identity与platform无凭据请求=401，外部internal=404。只有Gateway发布18080。无新增OpenAPI或Flyway。

本地使用`.venv/Scripts/python.exe scripts/deploy_rocketmq.py`按已提交SHA构建部署；使用`scripts/verify_rocketmq.py`执行真实发送及保留卷重建演练。identity管理员审计生产器已接入并通过环境开关启用；其他业务发布器尚未接入，不能通过添加地址就启用历史Outbox发送。

VM进入`/home/ub001/roamly-cloud/releases/92dd3c0c209dfcb232599151cc17a8e006c3f3b6/rocketmq`后，使用以下操作（后续发布以verified记录为准）：

```sh
docker compose up -d --wait rocketmq-nameserver rocketmq-broker
docker compose ps rocketmq-nameserver rocketmq-broker
docker compose logs --tail 50 rocketmq-nameserver rocketmq-broker
docker compose stop rocketmq-broker rocketmq-nameserver
```

不得添加`--remove-orphans`、删除卷或覆盖其他分组配置。受限store日志中重启末尾包含空记录边界与逻辑队列截断提示，本次已通过原消息恢复检查；不据此宣称完整日志无告警。恢复验收仅覆盖正常重建，ACL、业务幂等、延迟/死信、断电/强杀、多副本和跨版本回滚未验证。

首次ACL部署dbb0122已健康，官方管理CLI可读取新建验收账号与写权限；有限探针bootstrap返回Broker code=1，完整权限仍待验收。增加脱敏错误原因定位并消除探针重复repackage，不输出原始凭据或签名。

922d5f6探针的管理、真实发送/读取与全部权限拒绝检查通过，容器重建后再次通过。最终挂载核对发现Docker返回的Mounts数组顺序不稳定；改为按Destination排序后比较完整挂载对象，不忽略来源、权限或卷字段，随后重新执行全部验收。

c1fcb9b后的ACL重建验收业务检查均通过；最后日志安全读取因基础镜像tail仅接受POSIX的-n参数失败，已修正脚本，不涉及Broker权限或消息结果。


ACL最终证据：`docs/verification/rocketmq-acl.json`记录dbb0122 Broker、e42e6c6探针和重建后的5组结果。`aclImplemented`、`authorizationVerified`和`persistenceRecoveryVerified`均为true。该状态代表基础Broker、Topic映射、ACL和隔离测试信封；`businessTransportEnabled`仍为false表示通用业务发布器未启用，identity管理员审计是已单独验收的例外，当前使用RocketMQ Outbox生产端。

## 2026-10-19 W3C消息上下文（已实现）

identity审计生产端在roamly-domain-event消息用户属性注入当前W3C上下文，platform审计消费者提取后创建远程父子Span。传输属性不进入业务JSON，不影响Topic映射、ACL、eventId Key、Broker确认、Outbox重试、死信或Inbox去重。Span属性只允许固定消息系统、物理Topic和操作类型；真实eventId、用户、Token、正文与幂等键禁止进入Trace。本地实现、测试和VM联合验收均已通过。其他生产者仍使用无追踪兼容构造，不能据此宣称全部RocketMQ链路完成。


9a246c9的W3C消息验收使用真实identity审计事件，Tempo确认publish roamly-domain-event到process roamly-domain-event的直接父子关系，同时Outbox、Inbox和审计事实成立。首次运行暴露的审计调用方白名单偏差已修复，8条失败窗口事件按原eventId从死信恢复，重复投递去重再次通过。主机端口、ACL、Topic映射和数据卷均未改变；其他消息生产者仍未接入追踪。

## 2026-10-22 product审计生产账号（已实现）

已加入只写`roamly-domain-event`的`roamly-product-audit`账号生成、只读容器环境文件和增量bootstrap逻辑。现有密钥一律保留，脚本只创建缺失角色，任何既有字段漂移继续拒绝覆盖。有限探针已验证该账号真实发布成功，跨Topic、消费和管理操作均拒绝；保留数据卷重建NameServer与Broker后再次通过，既有业务和验收账号同时保持。凭据未进入探针输出、受限日志、镜像或Git，只有Gateway继续发布18080。本账号、ACL及product空草稿审计Outbox发布均已在VM验收；其他product领域事件仍未接入。

trade核销备注迁移使用独立生产身份`roamly-trade-audit`，只允许向`roamly-domain-event`发布；账号密钥采用一次生成、只读挂载和增量bootstrap，不复用product审计或订单延迟账号。VM有限探针已完成真实发布、跨Topic拒绝、消费拒绝、管理拒绝及保留卷重建后的重复检查，既有消息和其他身份继续有效，凭据未进入输出或受限日志；ACL子项标记“已实现”，证据见`docs/verification/rocketmq-acl.json`。trade业务Outbox到platform审计落库仍由备注接口子项单独验收。本变更不新增业务表、技术表或Flyway。

## 2026-10-23 trade延迟关单消息（已实现）

`roamly-order-delay`按RocketMQ 5.3.1的Delay消息类型显式创建。trade使用两个独立账号：生产账号只能发布该Topic，消费账号只能订阅该Topic和固定消费组；账号增量迁移保留全部既有密钥并拒绝覆盖漂移文件。发布端使用绝对毫秒时间`deliverTimeMs`，其值来自订单已落库的支付截止时间。官方语义依据：https://rocketmq.apache.org/docs/featureBehavior/02delaymessage/ 。

源码、单元测试、依赖树和bootstrap配置已通过本地验证。真实Topic类型、两账号正向能力与反向拒绝、到期前不可见、到期后消费、Broker中断恢复和product分支失败回滚重试均已在VM执行。当前消费失败使用RocketMQ原生重试并由30秒数据库扫描兜底；固定`roamly-dead-letter`写入和人工重放仍待统一实现。

首次trade VM启动失败已由运行时堆栈和依赖树定位为Protobuf二进制版本冲突：RocketMQ ACL 5.3.1传递3.20.1，而Spring Boot 4.0.8的OTLP链路包含按4.32.0生成的`opentelemetry-proto` 1.8.0-alpha。根依赖管理统一`protobuf-java`与`protobuf-java-util`为4.32.0后，identity、platform、product和trade均只解析RocketMQ 5.3.1、OpenTelemetry Proto 1.8.0-alpha和Protobuf 4.32.0，相关测试通过。该修复仍须以真实镜像启动及延迟消息全链路验证闭环。

受控复启已确认Protobuf异常消失，并继续暴露`TradeOrderDelayConsumer`双构造器未显式指定生产构造器的装配错误。生产构造器已标记`@Autowired`，测试直接断言Spring选择点，相关45项trade测试通过。旧trade镜像在两次失败门禁后都自动恢复健康，业务数据和消息卷未改动；修复后的真实链路仍待重新部署。

第三次门禁的Broker消息显示绝对时间、Tag、Key和信封均正确，Loki确认消费者按原消息执行三次；拒绝来自数据库`TIMESTAMP`秒精度与事件小数秒的错误严格比较。生产订单和验收夹具改为秒精度，消费者按数据库精度核对，并把Inbox身份统一为实际消费组。15分钟业务期限不变，旧镜像已自动恢复；新修复待完整复验。

第四次门禁已证明修复后消息在到期前不可见、到期后触发关单并提交Inbox、`OrderClosed`和库存恢复；仅验收脚本错误使用小写命令类型，未读到实际`PRODUCT_STOCK_RESTORE`回执。查询和清理条件已修正，完整故障恢复仍待下一次运行闭环。

最终`745a223`完成8组真实检查并保留新trade镜像：专用Delay Topic及ACL、截止前不可见和截止后一次消费、Broker中断原eventId恢复、product中断时Seata回滚Inbox/订单/返库、恢复后一次提交、双重幂等、夹具清理、旧镜像回退和当前恢复、只读根及唯一18080端口均通过。证据见`docs/verification/trade-order-delay.json`。短时等价夹具未替代完整15分钟墙钟等待；固定死信重放、进程强杀、断电、多实例重试风暴和TLS仍未验证。
