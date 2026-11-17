# 后端开发与设计契约

本文档约束 Roamly-cloud 的架构、接口状态、数据演进和阶段验收。运行时 OpenAPI 是 HTTP 契约真源；各服务 Flyway 历史是数据库结构真源。

version: 1
updatedAt: 2026-11-17
scope: Roamly 单体到独立微服务的等价迁移
reviewStatus: confirmed
implementationStatus: 已实现（本期单VM测试版）

2026-11-17 本期微服务迁移测试版完成最终交付门禁。冻结单体基线的214个公开操作全部由Gateway与九个业务服务承接，214/214方法路径、权限声明、运行OpenAPI、并发与资金证据通过，无法解释的业务差异为0。Maven Reactor 18/18模块成功，392份报告共1382项测试、0失败、0错误、50项按外部环境条件跳过；Python 197项测试和全部脚本语法通过。九个服务均以最小权限临时账号从空MySQL数据库执行真实Flyway迁移、校验完整表集与跨库1142拒绝，临时库和账号已定向删除。当前VM保持24个容器就绪、仅Gateway发布18080，校验和备份、独立internal网络/九新卷恢复、上一镜像回滚及当前恢复均已验收。证据见`docs/verification/final-delivery.json`、`flyway-empty-databases.json`、`parity-final.json`和`operations-final.json`；TLS/mTLS、多实例、多Broker、异机灾备、真实金融渠道与生产在线切换不属于本期完成口径。

2026-11-17 阶段22在本期单VM测试版范围内已实现。当前SHA创建受限校验和备份，并在独立`roamly-restore-*` Compose项目、internal网络和九个新卷中顺序恢复：九业务库及系统库、Flyway与代表行数一致；Redis完整RDB/AOF卷中的DB15随机标记按值SHA-256一致；RocketMQ `roamly-verification`标记消息按原key恰好一条；SeaweedFS代表数据文件逐字节一致；Nacos、XXL-JOB和Grafana均从恢复数据启动。恢复项目最终停止，当前24容器ID在备份恢复过程中不变、仅Gateway发布18080。随后在同一提交基点真实回退Gateway上一不可变镜像并恢复当前镜像，公开路由、文档与内部隔离复验；十个应用的领域回滚证据完成汇总，回滚后214项对齐再次通过。证据见`docs/verification/backup-restore-final.json`、`gateway-rollback.json`、`vm-reboot-recovery.json`和`operations-final.json`。单机备份不是异机生产灾备，断电、多主机和TLS仍属后续清单。

2026-11-17 阶段22运维与灾备工具已建立但运行演练尚未完成。`docs/OPERATIONS_RUNBOOK.md`固定定向部署、前向兼容回滚、故障处置和禁止项；`docs/BACKUP_RESTORE.md`固定当前SHA校验和备份及独立Compose项目/内部网络/新卷恢复。工具按8GiB VM容量顺序恢复MySQL/XXL-JOB、Redis、RocketMQ、SeaweedFS、Nacos和Grafana，不映射恢复端口、不覆盖现有`.env`、不删除任何卷。4项离线安全契约和Python语法通过；只有真实备份、恢复、版本回滚与当前环境复核全部完成后才关闭阶段22。

2026-11-17 阶段21在本期单VM测试版范围内已实现。最终门禁从冻结单体基线、九份当前Gateway聚合OpenAPI和214条逐操作运行证据三向核对：214/214方法与路径、214/214安全声明、九份运行文档与已提交部署文档逐字节规范化一致；181条必需认证路由使用唯一无效Bearer按OpenAPI内容类型探测，33条公开/可选认证路由执行无副作用非法参数探测，均无成功绕过或5xx。并发下单/支付关单/核销撤销/退款租约、金额账本与结算、51表唯一归属和九账号跨库拒绝均绑定现有VM证据，未发现无法解释的业务差异。128项运行导出operationId差异全部等于单体显式注解ID，177项响应声明差异继续保留在`contract-drift.json`，分类为已解释文档漂移而非业务结果差异；五个领域声明的通用导出模板由Gateway权威owner唯一对外，遮蔽声明单独列证。证据见`docs/verification/parity-final.json`与`database-boundaries.json`。Mock渠道、TLS、多实例、多Broker和生产切换按范围进入后续清单。

2026-11-17 阶段21无凭据探针发现三类客服附件上传在缺少multipart `file`字段时被兜底为500，而单体的`ServletRequestBindingException`分支返回400 `INVALID_PARAMETER`。微服务现显式处理`MissingServletRequestPartException`并复用相同错误码与文案；三个登录域的正常上传、权限、大小限制和对象存储逻辑不变。`85abceb`镜像已完成三路径真实Gateway 400、八张客服表逐表零变化、35项实际公开OpenAPI、上一不可变镜像回滚和当前恢复、只读根及唯一Gateway 18080复验；2项Java和4项部署契约通过。本缺陷标记“已实现”，证据见`docs/verification/support-multipart-parity.json`。

2026-11-17 阶段20在本期单VM测试版范围内已实现。统一终验以源码和真实运行态双向核对20个XXL-JOB处理器（19个源码文件全部接入`XxlJobTrace`）、6个与XXL互斥的业务本地回退以及1个无业务写入的SSE心跳例外；20个任务均启用、采用串行有界执行并至少存在一次成功记录。十个应用均具备Boot OpenTelemetry与Prometheus依赖，Prometheus 12/12目标`UP`，Tempo返回十个应用服务，Loki覆盖22个要求标签且本轮近30分钟2536行应用日志未命中已知密钥、Bearer或原始密码赋值。Grafana保持3个数据源和11个面板，24个容器运行且0不健康，仍只有Gateway发布18080；公开Actuator和`/internal/**`均返回404。证据见`docs/verification/observability-final.json`。外部告警接收器、TLS、多实例与多Broker高可用属于非阻塞生产化清单；此前“阶段20开发中”的过程结论均被本段取代。

2026-11-17 Discovery无关键词排序修复与Bootstrap恢复已完成VM闭环：`e70259d`先以认证XXL手动触发完成52页门店、2页商品校准，Product中断失败关闭、原runId续跑、JVM DNS窗口内受限重试、并发新事实保护、旧Discovery回滚和当前恢复均通过，10项检查且夹具0。随后最终门禁再次验证Seata提交/回滚/UNKNOWN恢复、Inbox恰好一次、四种排序、筛选与全候选分页、Long字符串化及100次Gateway性能，P50 48.910ms、P95 93.547ms，小于3秒目标；无关键词查询不再产生MySQL 8.4 `ORDER BY 0`错误。Product、Trade和Discovery运行实例在终验前后不变，仅Gateway发布18080。阶段13保持“已实现”，本轮修复标记“已实现”；断电、多Broker/多实例、TLS和阶段21全量单体对比仍按后续波次验收。

2026-11-17 VM构建空间已按引用闭合定向整理：未执行system/image/volume全局prune，只删除33条`source.local`缓存、2条可回收应用层缓存、40个无容器引用且不属于当前/直接回滚的历史测试镜像标签，以及11个未挂载历史release目录。根盘从78%降至73%，24个运行容器和45个数据卷不变，0个不健康容器，当前/回滚Discovery及恢复档案均保留。证据见`docs/verification/vm-build-artifact-cleanup.json`。

2026-11-16 Discovery认证手动触发已消除调度竞争，第三轮门禁的失败与恢复执行均真实入库；Product恢复健康后的前三次Bootstrap仍在15秒内命中JVM DNS正缓存的旧Docker端点，全部为受控网络不可达，业务异常未被吞掉。失败流程再次确认夹具0、上一Discovery恢复、数据库与卷不变。恢复门禁现以5秒间隔最多8次覆盖约35秒DNS缓存窗口，只要出现非网络类500即立即终止；22项离线测试待完整VM复验。该变化只调整故障验收等待窗口，不改变任务、投影或公开接口业务规则。

2026-11-16 Discovery Bootstrap第二轮复验发现直接改`trigger_next_time`存在XXL调度预读竞争：任务行已推进last/next时间，但该次未生成执行日志，来源故障门禁因此在240秒后超时并自动恢复。期间对“最近日志”的临时审计最初混用了MySQL UTC `NOW()`与XXL按`Asia/Shanghai`写入的无时区时间，修正时区后确认五秒任务频率正常，不存在任务风暴。部署门禁现改用XXL 3.4.2内部管理端的认证手动触发接口，固定空`addressList`、不允许覆盖执行器地址，仍以数据库终态日志验收；管理员凭据只在内存使用且不进入证据。22项离线测试和真实手动触发200探针通过，完整VM复验前继续标记“开发中”。

2026-11-16 Discovery无关键词修复首次VM部署的业务镜像已健康，但全量Bootstrap故障门禁在故意停止并重新启动Product后，首次恢复执行仍收到Docker网络短暂不可达，旧验证器只等待成功状态并在该次500后空等到超时。失败流程已精确清理夹具、恢复上一Discovery，未降级数据库或删除卷。部署门禁现读取每次XXL终态：只对`Network is unreachable`或`Connection refused`这两类来源重启窗口做最多3次、每次5秒的有界重触发；任何投影、SQL、权限或其他业务异常仍立即失败。21项离线测试和Python语法通过，VM完整复验前该修复继续标记“开发中”。

2026-11-16 阶段20 Trace覆盖探针发现Discovery无关键词查询返回500：券摘要窗口排序把“无关键词匹配分”直接拼成`ORDER BY 0 DESC`，MySQL 8.4把整数常量解释为不受支持的旧式列位置。单体SQL始终使用`CASE WHEN keyword IS NOT NULL ... THEN 1 ELSE 0 END`，不存在该缺陷，无需修改单体。微服务现对有/无关键词统一使用与单体等价的CASE表达式，仍保持关键词券优先、热销/低价代表券和全候选排序后分页规则；2项SQL契约测试待与Discovery模块回归、VM公开查询和P95复验一起完成。公开接口、权限、状态码、业务表和Flyway不变，修复在运行验收前标记“开发中”。

2026-11-16 Product Seata `UNKNOWN` Outbox终态恢复调度统一已完成VM验收：新增`productGlobalOutcomeRecovery`内网处理器，本地轮询限定为`seata.enabled=true && ray.job.enabled=false`，XXL处理器只在两项均启用时存在。处理器继续使用同一`SeataOutboxOutcomeRecovery`、1秒最小年龄和20条批量上限，只接受TC明确终态；缺失TC结果保持原事件`UNKNOWN/PENDING/attempts=0`并向调度中心报告失败。`4a53604`镜像完成19组门禁，覆盖两项5秒串行任务、在途排空、审计与发现事件隔离、Broker中断恢复、平台Inbox去重、旧镜像新处理器失败、当前镜像恢复、V2、公开OpenAPI不变、只读根和唯一Gateway 18080。前两次运行分别发现调度在途竞态和旧探针混入发现事件，均自动回滚、夹具清零且未放宽业务断言。5项Java聚焦测试、Product聚合compile、4项部署契约和Python语法通过；证据见`docs/verification/product-audit-job.json`。该子项标记“已实现”，阶段20仍须完成其余调度、日志与Trace覆盖终审。

2026-11-16 Grafana阶段20运行面板已完成VM验收：运行总览由8块扩展为11块，新增Seata事务状态PromQL、消息投递重试/积压日志信号和XXL-JOB任务失败日志信号。部署门禁经Grafana代理真实执行三条新增查询，并验证Prometheus、Loki、Tempo三数据源、10个应用健康数、12个抓取目标、当前无敏感合成Trace、SQLite强制重建持久化、只读根和唯一Gateway 18080。两类Loki面板只统计近5分钟受限失败/恢复信号，明确不是RocketMQ精确队列深度，不参与业务判断。首次部署因历史固定Trace已过查询窗口安全回滚；修正后每轮经Alloy私有OTLP发送当前Trace并按traceId精确查询，最终复验通过，证据只保存traceId SHA-256。证据见`docs/verification/grafana-deployment.json`、`loki-deployment.json`和`tempo-deployment.json`；阶段20仍须完成全部调度互斥、日志脱敏与Trace覆盖审计后才能关闭。

2026-11-16 Seata与十个应用的Prometheus采集已通过VM：2.5.0按官方配置启用compact注册器和私有`9898/metrics`，双资源AT探针真实生成提交、显式回滚和超时回滚后出现`seata_transaction`；Prometheus独立`seata-server`作业绑定当前Seata镜像与探针证据。Gateway及九个业务应用、Seata和Alertmanager共12个目标全部`UP`，十个应用的`jvm_info.application`正确，Seata PromQL返回事务序列；公开Actuator仍为404，仅Gateway 18080公开。证据见`seata-deployment.json`、`seata-transactions.json`和`prometheus-deployment.json`。Prometheus/Seata指标子项已实现，阶段20仍因Grafana任务/消息/事务面板和最终日志告警闭环保持“开发中”。

2026-11-16 Seata失败验收事务已完成受控恢复：Discovery终验的一次历史失败运行发生“全局回滚先完成、Product分支后注册”的竞态，随后旧脚本提前删除自有夹具，TC最终记录为`RollbackFailed`并保留一条Product Undo、一个分支和三把锁。清理逻辑现会先检查`roamly_seata.lock_table`，仍被Seata持有的商品夹具一律保留。专用工具先以只读模式核对状态、事务名、单一Product AT分支、三张锁表、四项Undo操作与锁键，并确认商品、Outbox、命令回执、订单和投影均为0；显式确认后在同一MySQL事务中精确清理1条Undo、3把锁、1个分支和1个全局记录，未删除业务行。随后Seata重启、Nacos注册、协调库边界、只读根和唯一Gateway端口复验通过；重启日志门禁改为绑定本次UTC窗口，避免历史容器日志污染结论。证据见`docs/verification/seata-failed-transaction-recovery.json`与`seata-runtime.json`；阶段20仍须完成指标、仪表盘与任务全链路后才能关闭。

2026-11-16 阶段17与18在本期Mock渠道测试版范围内已实现。`6f66f40` finance镜像完成两次真实`SIGKILL`：退款与结算Worker均在事务外`SLOW_ONCE`渠道调用期间以137退出，重启后先由MySQL确认30秒租约过期，再由XXL-JOB显式恢复扫描；两条链路都复用原渠道幂等键且仅形成一个渠道结果。退款保持单attempt、调用次数2、三条不可变冲回账本；结算保持单明细、调用次数2、单渠道流水及两个结果Outbox。三项finance任务状态、业务与技术夹具均恢复，上一V9镜像回滚和当前镜像复原、只读根及唯一Gateway 18080通过。本地五模块278项通过（infrastructure 35项含7项环境跳过、clients 59项、finance 184项），24项部署契约及全部Python语法通过。证据见`docs/verification/finance-fault-recovery.json`。此前“强杀未验证”及阶段17/18整体开发中的结论均为历史过程，已被本段取代；真实外部渠道、整机断电、多主机Worker、TLS和阶段21全量零差异仍是后续门禁，不反向降低本期测试版结论。

2026-11-16 Gateway阶段在本期测试版范围内已实现：214项基线路由、14项精确导出别名、内部路径拒绝、九服务Nacos、精确CORS白名单、Redis DB4逐路由令牌桶、Bearer/地址SHA-256键、统一429及Redis故障503均完成。测试环境提供九服务OpenAPI目录与唯一Knife4j入口；默认和prod关闭文档且所有环境拒绝Swagger UI。首次`ce289b7`发现并安全回滚Cloud Gateway限流存储故障放行哨兵；`784fd92`修复为稳定503，`dcf92a1`以业务20/40容量通过真实429、Redis停机/恢复、九份文档和端口隔离。当前版本进一步完成管理SSE 10项、商户WebSocket双Platform实例17项，以及上一不可变镜像`784fd92`回滚和当前`dcf92a1`恢复复验。Gateway 16项、部署/回滚/实时脚本契约与Infrastructure 35项（7项环境跳过）通过；根盘与Broker预检生效，仅Gateway 18080公开。证据见Gateway、SSE、WebSocket及回滚四份verification文件；TLS、多Gateway副本和跨主机高可用不在本期范围。

2026-11-16 阶段13与最后一项公开接口`GET /v1/shops/discovery`在本期测试版范围内已实现，当前实施矩阵为214/214。最终VM门禁覆盖真实Seata提交、末端失败全局回滚、同步回调失败后UNKNOWN保持及Trade V6原XID定时恢复；查询覆盖城市/分类/类型/关键词/定位、四排序、全候选排序后分页、销量与0至3券摘要选择、Long字符串化和错误码。100次Gateway采样P95为78.623ms，夹具与临时触发器清零、Inbox防重事实保留，运行容器不变且仅Gateway 18080公开。证据见`docs/verification/discovery-final.json`；此前所有“213/214”或“阶段13开发中”结论均为历史过程，已被本段取代。阶段21全量单体行为零差异验收仍未完成。

2026-11-16 Trade→Product全局提交回调可靠投递已实现并通过VM验收：真实Discovery故障注入证明Seata全局事务成功返回后，同步Product提交回调仍可能因网络失败丢失，而TC清理后的`Finished`不能作为提交证据。trade V6技术表`product_global_commit_delivery`使下单、关单和支付分支在对应Trade Outbox的同一Seata分支事务内登记PENDING投递；回滚时随分支删除、提交后才对Worker可见。低延迟路径仍解析原Outbox为`COMMITTED`并执行签名幂等回调；失败保留同一XID，由`tradeProductGlobalCommitDelivery`按数据库时间租约和lease token围栏重试。`cc19926`镜像完成正式V5→V6、独立空库V1→V6、两个执行器竞争、Product停机时恰好一次失败、恢复后同XID第二次确认、历史积压收敛、旧`21e8c21`应用在V6结构上健康运行及当前镜像恢复；最终启用5秒XXL任务，并以真实trigger/handle 200和待投递数0证明无人值守恢复。临时库、账号和容器均已删除，仅Gateway 18080公开。该子能力标记“已实现”，证据见`docs/verification/trade-global-commit.json`；阶段13仍须由Discovery最终查询/性能门禁关闭，阶段6的其他全链路故障项仍按其各自证据推进。

2026-11-16 波次0公开接口基线已重建为“冻结事实 + 当前实施矩阵”两层：原单体`61530c8`的214项`operations.json`保持只读，生成器以九份已部署OpenAPI、Gateway精确路由和显式状态策略生成`implementation-matrix.json`与`contract-drift.json`。当前方法/路径覆盖214/214、缺失0、额外86项均为`/internal/**`，Gateway覆盖214项基线并只保留14项已审查导出别名，安全声明214/214一致；最终Discovery VM证据补齐后实施状态为214项“已实现”。128项运行时operationId差异和61项响应声明缺失仍显式记录，不能用接口数量替代阶段21业务结果验收。矩阵测试、生成器、Python语法、服务边界及51表唯一归属门禁通过；阶段2和阶段21仍为“开发中”。

2026-11-16 Discovery定制死信与受限重放子能力已实现并完成VM验收：运行版本仍为`5d15bca`，商品和门店消费者保持五次重试、原body/eventId/路由元数据固定死信及`SEND_OK`后确认。合法信封与129字符门店名触发真实投影失败后，Broker中业务Topic和固定死信各仅一条，Discovery Inbox与投影均为0，受限replayer严格校验Topic/Tag/consumer/producer/聚合/shopId/version/eventId。另一个合法死信夹具以原body、原eventId显式重放两次，Broker可查询两条，Inbox仍为1且`projected_at`不变。探针动态读取实际死信队列且不持数据库凭据；应用容器和Discovery镜像未变化，临时凭据已删除，投影夹具清零并保留Inbox防重事实，根盘74%、仅Gateway 18080公开。基础设施35项（7跳过）、探针5项、工具6项及VM闭环通过，证据见`docs/verification/discovery-dead-letter.json`。本子能力标记“已实现”；无DDL、公开OpenAPI、业务状态机或eventId语义变化，阶段13仍因Seata商品分支、断电、多执行器、多Broker、TLS及阶段21保持“开发中”。

2026-11-10 Discovery门店事件韧性子能力已实现并完成VM验收：`af55ce9`在真实业务版本1..7后精确重投原eventId，确认Inbox仍为单行且投影名称、版本、发生时间和投影时间均不变；独立eventId的旧版本、同版本旧时间只消费不覆盖，同版本新时间按栅栏覆盖。超过投影列长度但通过信封校验的版本8效果失败同时回滚Inbox与投影，观察真实失败日志后仅以原eventId写防重墓碑停止毒消息重试，不生成新业务事件。所有注入均经Merchant Outbox、五秒XXL、真实Broker和Discovery消费组；旧Merchant/Discovery健康回退后当前SHA恢复，夹具归零。部署脚本16项、Python语法、Maven聚合打包和10组VM门禁通过，证据见`docs/verification/discovery-shop-events.json`。该子能力标记“已实现”，阶段13和公开发现接口仍因Seata商品分支、定制DLQ/重放、断电、多执行器、多Broker、TLS及阶段21未完成而保持“开发中”。

2026-11-10 Discovery全量Bootstrap子能力已实现并完成VM验收：`ee8ceee`启用独立`roamly-discovery`执行器和每日03:30串行任务，使用两套Ed25519身份分别限制为`merchant.discovery.reference-read`和`product.discovery.snapshot-read`。真实权威数据以页大小2完成55页门店与2页商品遍历；Product停机时Shop轮次完整提交、Product检查点保持RUNNING，恢复后复用原runId完成。版本99并发投影未被旧快照覆盖，运行中新增缺源投影保留，运行前陈旧投影清理；最终页大小恢复200。源数据非法行0、夹具0、旧Discovery在V4上健康回退后当前镜像逐字节OpenAPI恢复，Merchant/Product镜像与Finance V9不变，唯一公开端口18080。首次缺身份失败`a0eaa22`也已记录且安全恢复。证据见`docs/verification/discovery-bootstrap.json`。本子能力标记“已实现”；阶段13和`GET /v1/shops/discovery`仍因Seata商品分支、定制DLQ/重放、断电、多执行器、多Broker、TLS及阶段21未完成而保持“开发中”。

2026-11-10 Merchant→Discovery门店增量投影子能力已实现并完成VM验收：`08ba94b`完成正式V4→V5、空库V1→V5、业务版本1至7、独立ACL、两类中断与跨版本恢复，`af55ce9`进一步完成原eventId重复、旧版本、同版本时间栅栏和Inbox/效果事务回滚门禁。Merchant既有门店`discovery_version=version`且`update_time`逐行保持；审核建店、治理停用/恢复、点评创建/更新/删除均产生完整`ShopDiscoveryChanged`，Outbox确认、Broker接收、Discovery Inbox去重和全字段投影一致。独立Pub-only/Sub-only ACL、跨Topic/跨Group/反向读写/管理拒绝和`merchantDiscoveryDelivery`五秒XXL任务均通过；旧Merchant/Discovery在前向结构上健康回退后当前SHA恢复。Product与Finance V9未变化，仅Gateway 18080公开，业务/投影/Outbox夹具清零并保留Discovery Inbox重放防线。证据见`docs/verification/discovery-shop-events.json`。门店增量及其消息韧性子能力标记“已实现”，全量bootstrap也已实现；阶段13和公开发现接口仍因Seata商品分支、定制DLQ/重放、断电、多执行器、多Broker、TLS及阶段21未完成而保持“开发中”。

2026-11-10 门店增量链路部署前并存、积压与迁移门禁已补强：merchant实时通知发布器显式绑定`merchantRealtimeProducer`，避免门店发现Producer启用后依赖参数名回退选择Bean；Spring上下文测试同时启用两种传输并确认两个发布器可创建。Discovery门店新消费组改为从最早可用位置消费，保证消费者首次启动前已经提交到Broker的`ShopDiscoveryChanged`不会被跳过；配置测试固定该策略。V5回填显式保留`shop.update_time`，避免新增技术版本触发MySQL `ON UPDATE`而改变业务排序和事件时间；迁移契约已固定该要求。公开HTTP、事件载荷和业务规则均未变化；该段为运行前门禁记录，实际VM结果已由上一段`08ba94b`验收覆盖。

2026-11-05 Product→Discovery商品增量投影子能力已实现并完成VM验收：`c08c4f8`在根盘73%预检、74%构建后通过14组门禁。真实公开商品创建/更新在product本地事务写完整`ProductDiscoveryChanged`，Product最小权限账号发送至`roamly-domain-event`，Discovery独立Sub-only账号以Inbox和投影效果同事务消费；重复eventId、旧版本、同版本旧/新时间、121字符毒消息回滚、消费者重启/停机追平、Broker停机时`SENT`保留同eventId及恢复确认均通过。Product旧镜像合同回滚、首次Discovery恢复缺席和当前双服务恢复通过；Product V2、Discovery真实V1至V4、Finance V9保持，实际OpenAPI/Knife4j和外部`/internal/**`拒绝通过，24组件健康且仅Gateway 18080暴露。验收夹具和Outbox均0，按消息保留策略仅留下9条Discovery与5条platform审计Inbox防重事实；未删卷或降级数据库。该子能力标记“已实现”，但阶段13及`GET /v1/shops/discovery`仍因Merchant门店完整事件、真实全量bootstrap、Seata XID分支、定制死信重放、断电/多Broker/TLS和阶段21未完成而保持“开发中”。证据见`docs/verification/discovery-product-events.json`及实际OpenAPI导出。

2026-11-05 Discovery Broker故障门禁断言已对齐既有Outbox语义、完整复验待执行：新Product快照已越过真实Inbox/投影、重复、乱序、同版本时间栅栏、毒消息事务回滚、Discovery重启和消费者停机恢复；Broker停机后真实v4商品写仍提交，Outbox同eventId重试9次。验收脚本误等`PENDING`，但`JdbcOutbox`既有契约是领取时置`SENT`，发送失败保持`SENT`、清空租约并设置下一可用时间，只有Broker确认才转`CONFIRMED`。门禁现显式检查`SENT + attempts>0 + lease_token/lease_until为空 + available_at存在`，并新增离线契约测试；失败批次已恢复旧Product、Broker健康、Discovery/发布指针缺席、23组件运行和自有夹具清理完成。该修正不改业务代码、表结构、公开接口或消息语义；第三次VM复验通过前阶段13仍为“开发中”。

2026-11-05 Product草稿完整快照修复已完成本地验证、VM复验待执行：`ProductDraftUpdateTransaction`在条件更新主表并替换子表后，不再仅修改更新前锁定实体的版本，而是在同一事务内按主键重读商品并校验门店和目标版本，再用重读后的标题、库存、金额、状态和数据库更新时间写审计与`ProductDiscoveryChanged` Outbox并作为响应返回；重读缺失或不一致会回滚整个本地事务。部署门禁查询改为独立读取Inbox数量、标题和版本，不再用`CONCAT`混淆NULL与无行。2个聚焦类10项测试、Product/Discovery聚合compile、Python语法和34项部署安全测试通过；无DDL、依赖、公开OpenAPI、权限或状态机变化。单体路径更新后本就通过`selectById`重读响应，且审计不接收商品快照，经只读核查不存在同类缺陷，未机械修改。真实Broker、重复/乱序、故障恢复和回滚门禁尚未重跑，阶段13保持“开发中”。

2026-11-05 Discovery二级制品清理与第二次真实复验已安全收口、商品更新快照缺陷待修复：153个历史release目录经Git可重建、verified/显式回滚、容器挂载和硬链接审计后，有132个符合清理边界；按实际占用从大到小只删除达到73%门禁所需的最少72个，释放约32.70GB，根盘由89%降至73%，另外60个候选和21个保护目录保留。未删除镜像、容器、数据卷、build cache、恢复目录或环境文件，304镜像、25容器、45卷、ba31准备镜像和当前/直接回滚制品保持；清理前既有6个Platform历史回滚镜像缺口未扩大。随后Product最小权限账号真实`SEND_OK`、ACL和服务启动通过，v1商品事件到达Discovery Inbox且只消费一次，但投影标题仍为空；失败流程已恢复原Product、移除首次Discovery、保持发布指针缺席并清理自有业务夹具。根因是草稿全量更新后用更新前锁定实体生成`ProductDiscoveryChanged`，验收又以`CONCAT(NULL,...)`误报为无投影行。阶段13和公开发现接口继续“开发中”，证据见`docs/verification/discovery-release-gc-retention-audit.json`、`discovery-release-gc-execution.json`和`discovery-product-events-attempt-20261105T124020Z.json`。
2026-11-05 Discovery门店增量链路已完成本地源码、运行验收待执行：merchant新增V5 `shop.discovery_version`，从既有治理`version`回填但后续独立递增，避免点评聚合变化破坏管理端`expectedVersion`。入驻审核建店、门店治理和成功点评创建/更新/删除在原merchant本地事务内追加完整`ShopDiscoveryChanged`快照；既有不完整`ShopReviewChanged`只服务点评媒体恢复，新的专属发布器按eventType精确领取且使用独立ACL生产身份。discovery新增独立门店消费组、Inbox去重、完整投影写入以及`aggregateVersion + occurredAt`防旧覆盖；bootstrap同版本快照也增加时间栅栏，避免重建覆盖较新的实时事件。相关六模块330项通过，0失败/错误，8项条件跳过，聚合compile通过；真实merchant V5迁移、Broker ACL、XXL任务、重复/乱序/故障恢复、跨版本回滚与VM业务结果尚未验证，因此阶段13和公开发现接口继续“开发中”。

2026-11-05 Discovery商品事件首次真实写入门禁发现Broker磁盘保护，已完整恢复、修复门禁开发中：ba31 Product/Discovery通过制品、finance V9、ACL和启动门禁后，公开商品创建产生`ProductDiscoveryChanged`，但同一eventId在90秒内13次发送失败，Outbox保持`SENT`且未错误确认。独立product-audit最小权限探针同样收到Broker code 14；Broker实际`diskMaxUsedSpaceRatio=75`，根盘89%虽低于旧脚本91%阈值且容器健康，消息写入仍被拒绝。失败后原Product已恢复，Discovery容器/指针不存在，业务/Outbox/投影夹具0，消费组lag 0，finance V9和23组件保持，仅Broker按保留策略留存已越过的物理消息。部署门禁现改为根盘必须低于75%，并在任何ACL或应用变更前使用既有Product专属账号真实发送`SEND_OK`探针；Broker健康不再等同可写。下一次resume必须先通过二级镜像保留审计把磁盘降至73%以内。证据见`docs/verification/discovery-broker-disk-write-gate.json`。

2026-11-05 Discovery恢复部署安全门禁已补强、业务复验待执行：完整只读审计核对313个镜像、25个容器、172份verified/Compose/验收文件和1120条引用，0读取失败、0未解析；随后只按完整image ID移除9个无容器、无发布/回滚引用且Git源码可重建的历史trade镜像，根盘由91%降至89%，Broker、23组件、finance V9及ba31 Product/Discovery准备镜像保持。未执行全局prune，未删除容器或数据卷。resume现额外绑定失败证据中的精确image ID、OCI revision、不可变基础镜像层、入口/用户/工作目录及`Healthcheck.class`摘要；基础digest标签存在时直接核对，标签已被清理时要求与当前verified Gateway共享现场确认的三层完整JDK基础前缀且双方各有独立后续层。部署前后核对finance verified镜像和真实Flyway V1至V9；Product/Discovery指针通过临时文件原子替换，第二项失败会恢复首项旧指针。34项离线安全测试、Python语法和diff检查通过。该工具加固不代表商品事件链路已验收，Discovery仍未运行；证据见`docs/verification/discovery-image-gc-audit.json`与`discovery-image-gc-execution.json`。

2026-11-05 Discovery首次部署启动缺陷已本地修复、运行复验开发中：`ShopDiscoveryService`同时保留生产两参构造器和测试Clock构造器时，Spring无法自动选择注入入口，首次容器启动以`NoSuchMethodException: ShopDiscoveryService.<init>()`失败关闭。现为生产构造器显式添加`@Autowired`，并用真实`AnnotationConfigApplicationContext`固定无需伪造无参构造器即可创建Bean；6项Service测试与discovery聚合compile通过。失败批次已恢复原Product，Discovery容器与发布指针仍不存在，其他23组件及finance V9保持健康；Discovery数据库V1至V4迁移已成功且六张事实/投影表为0行。商品增量VM业务门禁尚未开始，接口与阶段13继续开发中，证据见`docs/verification/discovery-product-events-attempt-20261105T115319Z.json`。

2026-11-05资金执行租约数据库时钟收口已实现并通过VM：finance退款与结算领取均由MySQL `TIMESTAMPADD(SECOND, leaseSeconds, CURRENT_TIMESTAMP(6))`生成`lease_until`，扫描、原子领取、管理员FAILED重试及结果回写统一由数据库当前时间裁决；锁定attempt查询直接返回`leaseActive`，应用不再把`TIMESTAMP`映射成`LocalDateTime`后与Asia/Shanghai业务Clock比较。管理员对FAILED退款重试会锁定并分类全部历史attempt：`SUCCESS/WAITING/RETRY_WAITING`、有效`PROCESSING`和未知状态均409；多attempt中出现任何`PROCESSING`也保守409；全部为`MANUAL_REQUIRED/FAILED`时按`created_time,id`复用最早attempt及原渠道幂等键；仅单个且数据库判定租约已过期的`PROCESSING`允许复用。重置SQL只接受上述失败终态或数据库判定过期的`PROCESSING`。`next_retry_at`仍沿用既有应用业务时间参数和10秒重试语义，不随本次租约修复改写。新增finance V9只处理单实例升级前的旧偏移租约：依据两类Worker构造器固定5至300秒硬上限，把超出数据库当前时间300秒的`PROCESSING`租约收口为当前数据库时间，并清除`WAITING/RETRY_WAITING`残留租约；不改状态、重试时间、列型、全局或JDBC时区。37项聚焦测试、包含finance完整180项在内的五模块274项聚合（infrastructure 35项含7项环境跳过、clients 59项）及聚合compile通过；`0841f65`仅定向更新finance，通过8组VM门禁：临时空库真实Flyway1..9（15表）与正式V8→V9、12行owned迁移夹具业务字段不变、两类租约配置30秒而SQL实测29秒、UTC与+08会话一致、未来保护/过期可领、旧owner/过期owner结果拒绝、两条真实JDBC事务在barrier后竞争各单赢家。迁移前真实PROCESSING/旧偏移/等待残留、Seata全局/分支/锁/undo及UNKNOWN事实均0；暂停三调度、消费离线及Nacos/Gateway退场后才启动新静默镜像。当前finance已为V9，37项运行OpenAPI不变，23组件健康、唯一Gateway18080，原三任务与消费恢复，夹具/临时库/临时账号均0。旧制品仅在network-none且从未启动的容器中检查，未执行旧Worker回滚。13项部署离线测试及5项managed脚本V9夹具测试通过；后者已改用数据库相对时间，未重跑完整managed VM。证据见`docs/verification/finance-execution-lease-clock.json`。阶段17/18仍因真实渠道、强杀、断电、多实例、TLS、其他业务时间字段及阶段21全量验收未完成而开发中。

V9维护与兼容性检查要求：停止旧finance并暂停原三项XXL调度，确认退款消费离线、Nacos实例0/Gateway资金路由503且无在途事务后才执行迁移；新维护镜像同时关闭任务、退款消费、资金生产、Nacos及Seata。V9后的旧Worker不兼容数据库时钟语义，禁止作为主finance启动或接入Nacos/Gateway；本次只从network-none、从未启动的容器提取旧制品核对静态合同，`workerRollbackVerified=false`。失败只允许恢复当前新静默镜像或保持finance停机，停机不确定时保留夹具恢复事实。当前新版复核及清理完成后才恢复原任务/消费；静态制品检查不等同业务回滚。

2026-11-05三项退款写入口与锁序修复已实现：`POST /v1/admin/refunds`、`POST /v1/admin/refunds/{id}/retry`、`POST /v1/merchant/after-sales`以`eb2c66e`仅定向部署trade/finance后通过10组真实VM门禁。同订单消费者与管理员对不同券并发均在40秒内成功，`information_schema.INNODB_METRICS.lock_deadlocks`保持1→1；同步覆盖Seata末端失败回滚、同键恢复、四依赖停机503、trade停机已完成单券重放、RocketMQ中断/恢复、FAILED复用原attempt与首次渠道键、唯一lease token及重复消息去重。trade/finance运行OpenAPI各37项，旧镜像合同回滚和当前恢复通过，23组件健康且应用只读根，唯一Gateway 18080，业务夹具及限定nonce剩余0，跨库读取1142。40项finance聚焦测试和聚合compile已通过，未新增DDL或改变金额/权限/状态机口径；公开清单由210推进至213/214已实现，仅`GET /v1/shops/discovery`仍开发中。该批`eb2c66e`历史验收使用V8旧租约语义；现由`0841f65`独立完成V9绝对租约专项VM验收，原10组历史证据不被改写。阶段17/18整体保持开发中，真实渠道、强杀、断电、多实例、TLS及阶段21全量对齐未完成。证据见`docs/verification/managed-refund-writes.json`，两次验收脚本失败及安全恢复另保存在同SHA attempt证据。

2026-11-05剩余接口进度：三项退款写入口已完成finance创建/人工重试、trade管理来源预占、独立签名scope、待审核不唤醒、FAILED复用原attempt/渠道键及唯一租约token；同步单体将退款说明上限与`varchar(100)`对齐，并修复同节点旧Worker可提交重领租约结果的缺陷。部署前审计发现消费者退款原为trade订单/券锁后再写finance、管理来源原为finance订单守卫后再锁trade，存在同订单跨来源锁反转；现新增只读券归属订单解析，将消费者路径统一为“事务外解析不可变orderId → finance订单守卫 → finance命令去重 → trade订单/券锁 → finance事实写入”，且单券公开幂等指纹不变。已完成的同指纹命令仅在Outbox存在相同XID和退款聚合的全局`COMMITTED`证据时走只读重放，保持trade短暂不可用时返回原结果；未知/未完成全局状态继续权威路径。五模块532项聚合零失败（infrastructure 35项含7项环境跳过、clients 59、trade 272、finance 166），包含真实随机端口内部OpenAPI/Knife4j。首次VM尝试真实发现Seata自动向product只读展示GET透传XID而被既有安全门禁拒绝；trade现仅在该只读调用期间摘除并finally恢复XID，写库存命令仍传播XID，14项聚焦回归通过。最终`eb2c66e`已完成真实MySQL/Seata/MQ/Gateway及并发门禁、旧镜像回滚和当前恢复，见上述10组验收记录。discovery已完成Boot读取应用、V3/V4投影结构、可恢复历史bootstrap、merchant/product最小权威快照，以及默认关闭的商品完整快照增量链路：product本地写与Outbox原子，Seata库存/销量事件持XID等待明确结果，discovery以Inbox和版本栅栏更新投影。相关五模块529项零失败（8项环境跳过）；门店实时事件、真实Broker/ACL/MySQL、死信重放、全量bootstrap与VM仍未完成，详见`docs/DISCOVERY_ALIGNMENT.md`。当前公开清单为213/214已实现、1项开发中；资金绝对时间租约P1专项已通过V9运行验收；阶段17/18运行韧性、真实渠道及阶段21全量行为对比仍未完成。

2026-11-05五接口并行批次已实现：核销备注由trade窄更新自有事实并以本地Outbox、RocketMQ和platform Inbox投递脱敏审计；消费者公开资料由identity编排content原始互动统计，城市偏好先经merchant权威校验再短事务更新已有资料；公开门店由merchant完成筛选、距离、排序和分页，product只提供商品适用关系。公开路径、DTO、权限、错误顺序、历史快照和业务口径保持单体一致，不跨库Join、不共享Entity。trade/platform 66项聚焦测试、门店26项、资料相关聚合444项（30项既有环境测试跳过）零失败；提交`2256b1f`、`45d4d43`、`5c56eb2`分别完成14、10、9组VM检查，覆盖实际OpenAPI、权限、依赖/Broker/platform故障恢复、消息去重、旧镜像基线回滚、跨库1142、夹具清理、23组件隔离及唯一Gateway 18080。单体同时以`6bbfea1`修复备注旧快照覆盖并发状态、以`89f31c6`修复门店大页码偏移溢出。本批无DDL或依赖升级，证据见三个专题文档与`docs/verification/redemption-note.json`、`public-shops.json`、`identity-profile-city.json`；214项公开接口现为205项已实现、9项未实现，阶段21全量行为对比仍未完成。

2026-11-04核销查询四GET已实现：商户/管理端列表与详情共用31字段，finance独立只读批查保留最新退款展示与任意历史成功筛选的区别。候选每100条按时间/ID游标扫描后计数分页，避免批间置顶插入重复；管理前置门禁保持会话/改密、参数、角色权限顺序。302项聚合（7项环境跳过）及修正后19项专项零失败；`4de7da1`仅trade镜像通过14组VM门禁及旧版四接口缺失、当前恢复后完整复验，涵盖123候选、31字段/快照、权限、三依赖故障、实际OpenAPI/UI、V5/V8、跨库1142、夹具清零及23组件/其余八应用保持。原27项操作和Schema不变，当前31项唯一操作。无DDL、新依赖或资金写权限变化，见`docs/REDEMPTION_QUERIES.md`及`docs/verification/redemption-queries.json`。214项公开接口清单现为200已实现/14未实现，证据核查见`docs/MIGRATION_GAP_AUDIT.md`，不等于阶段21全量行为验收完成。

2026-11-04下一批准备：身份资料三接口与退款/商户售后七接口仍未实现；已并行完成源码落点、内部最小契约建议和按文件分工设计，见[身份资料准备](docs/NEXT_IDENTITY_ALIGNMENT.md)与[退款售后准备](docs/NEXT_REFUND_ALIGNMENT.md)。USED资格、FAILED人工重试、退款渠道幂等键稳定及两种历史金额口径须先固定；头像需持久操作意图与未知结果向前恢复。所有建议scope/DTO/技术表均未创建，默认城市差异仅记录待核查，不在本轮悄然改动业务。

2026-11-04核销资金权威批查已实现：finance内部只读批查按1至100对引用分别返回最新退款、任意历史成功退款和结算明细存在性，保留单体各自口径。独立finance.redemption.read身份及16KiB正文限制，不接收Bearer/XID/幂等键，响应缺状态时Feign解码失败。207项聚合（7项环境跳过）及8项专项通过；`3ee2e15`仅finance镜像10组VM门禁、旧版接口缺失及当前恢复后完整复验通过，含真实SQL各状态/ID排序、三类批次、Long精度/100项、读写身份双向拒绝与并发重放、实际OpenAPI/UI、V8/跨库1142、七类夹具清零、23组件及其余八应用保持。原29项操作不变，当前30项唯一操作。无DDL、新依赖或公开接口变化，现有环境文件不覆盖；trade业务接线及核销列表/详情已在后续批次实现，见`docs/REDEMPTION_FINANCIAL_CONTEXT.md`与`docs/verification/redemption-financial-context.json`。

2026-11-04商户核销收入明细已实现：`GET /v1/merchant/redemptions/{id}/income-breakdown`只读trade八项冻结收入快照；merchant提供独立核销读取资格，保留核销员可读、经营门禁/Token注销及ID解析前授权，不套用ORDER_READ。424项聚合零失败（7项环境跳过）；`63ead07`双服务镜像通过10组VM门禁、旧版两新操作缺失及当前恢复后完整复验，覆盖三角色/两门店、撤销/零值/大金额、原订单权限、状态即时生效、merchant停机503恢复、实际OpenAPI/UI/八字段Schema、V4/V5、跨库1142、六类事实只读、七类夹具清零、23组件与其余七应用保持。原merchant 52项/trade 26项操作不变，当前53/27项唯一操作。无DDL、新依赖、scope、网关或单体改动；后续finance权威状态接口已单独验收，trade尚未接线，列表/详情仍未实现，详见`docs/MERCHANT_REDEMPTION_INCOME.md`及`docs/verification/merchant-redemption-income.json`。

2026-11-04商户订单列表已实现：`GET /v1/merchant/orders`保留经营门禁先于参数绑定、ORDER_READ、门店隔离、六状态精确筛选、默认size=20和原历史零补贴摘要。merchant新增仅trade签名可调用的订单读取资格，复用当前Token注销与门店状态门禁；trade仅缓存本次请求回执并读取自有订单，不复制权限目录。`16cd7eb`双服务镜像通过12组VM门禁、旧版两个新操作缺失及当前恢复后完整复验，覆盖多角色/两门店、状态变更/注销、历史字段/排序、merchant停机503恢复、实际OpenAPI/UI、V4/V5、跨库1142、七类夹具清零、23组件与其余七应用容器保持。413项聚合（7项环境跳过）及10项专项零失败，后续merchant compile通过；原merchant 51项/trade 25项操作完整不变，各增加1项唯一操作。无DDL、依赖、scope、网关或单体改动；详见`docs/MERCHANT_ORDERS.md`及`docs/verification/merchant-orders.json`。其他核销查询继续迁移，全量运行单体对比仍待阶段21。

本子项修复MVC配置提前创建Feign的循环初始化，改用延迟解析并保留回归；未开启循环引用。后续只修正验收夹具满足原CHECK和新内部OpenAPI命名，未放宽约束或业务规则。全部失败尝试均自动清理并回退，最终完整复验通过。

2026-11-04消费者券包列表与详情已实现：保留本人到期UNUSED券以数据库NOW()惰性过期、六状态不trim筛选和默认分页；当前展示复用product/merchant权威摘要，非法状态400、归属404和展示故障503仍保留已提交过期，identity拒绝及非法分页不刷新。`934b91c`仅trade镜像通过13组VM门禁、旧版两接口缺失及当前恢复后完整复验，覆盖全部券状态/时间/字段、筛选后分页、并发和NOW边界、三个依赖故障、V2/V4/V5、跨库拒绝、八类夹具清零、23组件和其余八应用容器保持。242项本地回归零失败（7项环境跳过），实际OpenAPI/UI及分页Schema补验通过。无DDL、依赖、服务身份、网关或单体改动；详见`docs/CONSUMER_VOUCHERS.md`及`docs/verification/consumer-vouchers.json`。商户订单和其他核销查询继续迁移，全量运行单体对比仍待阶段21。

2026-11-03消费者主动取消已实现：`DELETE /v1/users/me/orders/{orderId}`保留实时消费者认证、归属404隐藏、待支付限定、重复409及到期未关闭仍可取消；短Seata事务提交状态、product返库和USER_CANCELED Outbox。`33270f2`仅trade镜像通过14组VM门禁、旧版健康回退/DELETE缺失及当前恢复后完整复验，覆盖双库末端失败补偿、两依赖故障、重复并发、支付/取消双向、真实XXL-JOB关单/取消双向、实际OpenAPI、V5/V2/V8、跨库拒绝、十类夹具清零、调度恢复、23组件和其余八应用容器保持。本地232项聚合（7项环境跳过）及15项专项零失败。无新依赖、业务迁移或授权变化，验收临时触发器已清理；单体原条件更新和本地事务具备同等保护，本轮未改动。证据见`docs/verification/consumer-order-cancel.json`，全量运行单体对比仍待阶段21。

2026-11-03消费者订单详情已实现：`GET /v1/users/me/orders/{orderId}`先校验消费者及订单归属，再按序号读取trade自有用户券；商品/门店当前展示通过既有签名摘要读取，保留历史金额、补贴和来源及“存在发券即SUCCEEDED”的paymentStatus。`0879d85`双服务镜像通过11组VM门禁、旧版健康回退及恢复后完整复验，覆盖五种券状态、券码/序号/各自关联、缺失和下架停用展示、三依赖故障、逐请求只读、V2/V4/V5、跨库拒绝、夹具清零、23组件与其余七应用容器保持。本地342项最终零失败（7项环境跳过），单体首图越界同步`6b91e1b`且1项回归通过。无DDL、新依赖或网关变化，不自动过期券、创建二维码或推断finance支付。证据见`docs/verification/consumer-order-detail.json`；全量运行单体对比仍待阶段21。

2026-11-03消费者订单列表已实现：`GET /v1/users/me/orders`按当前消费者隔离，`REFUNDING`保留售后聚合语义；当前券型从product权威批次读取全部候选后计数分页。`2615311`双服务镜像完成11组VM门禁与旧版回退/当前恢复后完整复验，覆盖102候选跨批筛选、四券型、归属、历史补贴/来源、空/删除关联、依赖故障、只读事实、V2/V5、跨库拒绝、夹具清零及其余七应用容器保持。trade仅用参数JSON_TABLE展开ID，不跨库Join；真实MySQL亦验证2^53以上及Long上界精确表示。本地334项聚合零失败（7项环境跳过）及后续10项聚焦通过，无DDL、依赖、网关或单体业务变化。证据见`docs/verification/consumer-orders.json`。

2026-11-03管理端订单详情已实现：`GET /v1/admin/orders/{id}`由trade保留历史订单快照，product和merchant签名只读接口提供当前摘要；下架、停用仍展示，明确业务404才返回空摘要，依赖故障503。`c944436`三服务镜像完成18组VM门禁、旧版回退/接口缺失及当前恢复后完整复验，三库逐请求只读比对、夹具清零、V2/V4/V5、实际OpenAPI、23组件健康和其余六应用容器保持均通过。沿用交易读取scope及凭据，无DDL或依赖变化；首图逗号分割缺陷同步单体`61a50ba`。本地聚合483项零失败（7项环境跳过），随后7项详情聚焦与单体1项回归通过；全量运行单体对比仍留待阶段21。证据见`docs/verification/trade-admin-order-detail.json`。

2026-11-03管理端订单列表已实现：`GET /v1/admin/orders`复用trade已有`TRADE_READ`权威鉴权，仅查询本库订单快照。`745a46b`完成10组VM门禁，含六种状态、稳定分页、极大页码、字符串ID与金额摘要、即时改密限制、identity故障恢复、订单事实只读、实际OpenAPI/Knife4j、V5与跨库拒绝、夹具清零及旧版回退后完整复验。infrastructure 33项（7项环境跳过）、clients 45项和trade 125项零失败；无DDL、新依赖、内部契约或网关变化。证据见`docs/verification/trade-admin-orders.json`，详情与其他交易查询仍待迁移。
singleMonolithBaseline: 61530c8

2026-11-03阶段22正常重启恢复门禁子项已实现：只读VM检查通过23容器健康、九应用与各自远端权威发布清单镜像一致、应用只读根、无OOM、Gateway唯一18080端口、八服务共250项运行OpenAPI、城市/分区200及内部和Actuator404，检查期间容器重启数不变。修正identity导出遗漏的两个已有内部GET，未改运行接口。六项门禁回归、Python语法及服务数据边界检查通过，证据见`docs/verification/vm-reboot-recovery.json`。不改变业务、Flyway或依赖，阶段22整体继续开发中，断电、备份恢复和跨版本演练另验收。

2026-10-15已完成子项：platform管理端30秒一次性事件票据与SSE建连，`roamly-realtime-event`最小权限消费、Inbox去重、签名Redis跨实例SSE与merchant WebSocket投递，以及管理员会话跨platform实例失效均已通过本地与VM验收。其他业务域生产仍未实现。

2026-10-27当前子项：RocketMQ、identity审计消息链路、Seata协调器及阶段14订单、阶段15支付均已完成VM验收。阶段16的商户券码/二维码预览、消费者固定二维码、确认核销、次卡递减、撤销、finance正反向账本和Outbox也已完成真实Gateway、双库提交/回滚、依赖故障及跨版本恢复验收，阶段16标记“已实现”。阶段17的消费者退款申请/查询、管理端只读与审批/驳回、30秒数据库租约、事务外Mock渠道、10秒重试、过期Worker恢复、trade结果命令、支付/逐券/不可变账本结果事务、RocketMQ唤醒与XXL-JOB扫描均已完成VM验收，阶段17当时按该批子项验收标记“已实现”；2026-11-05确认资金绝对时间租约P1后曾调整为“开发中”；该P1现已由V9专项通过，整体仍因真实渠道和运行韧性保持“开发中”。毒消息死信查询/人工重放、真实渠道、真实进程强杀、断电、多实例租约竞争、TLS及阶段21仍未完成。详见[交易对齐记录](docs/TRADE_ALIGNMENT.md)、[资金对齐记录](docs/FINANCE_ALIGNMENT.md)、[事件持久化记录](docs/EVENT_STORAGE.md)和[Seata对齐记录](docs/SEATA_ALIGNMENT.md)。

2026-10-27数据库边界门禁已随当前迁移历史校正：单体仍固定为51张业务表，单体新增的`command_deduplication`按技术表处理；九个服务库包含51张业务表、36张通用技术表和4张服务专用恢复/协调技术表，共91张（不含Flyway历史）。VM已重新验证各库当前V2至V8迁移、精确表集、已批准结构演进以及九个账号的跨库读取拒绝；本次只维护验收真源，不改变业务逻辑或数据库结构。

## 1. 维护规则

RocketMQ实测取舍：原计划含句点的Topic名称被5.3.1客户端拒绝，物理Topic改用连字符；已有Outbox保留逻辑名称，由传输层固定白名单映射。`roamly-verification`仅用于基础探针；identity管理员审计已接入真实RocketMQ生产端，其他业务适配器仍开发中。

- 阶段开始将目标能力标记为开发中；仅在实现、权限、校验、测试、OpenAPI、编译和文档一致后标记为已实现。
- 服务只写入本服务数据库的表。禁止跨库 Join、跨服务 Mapper、共享 Entity 和共享可写表。
- 公开 HTTP 接口保持单体 v1 路径、DTO、VO、字符串 ID、错误码和认证语义；网关对外提供 api v1 路径。
- internal v1 路径仅允许携带服务身份和追踪上下文的内部调用；网关拒绝外部请求。
- Flyway 已执行版本不可修改；结构调整只能新增有序迁移。
- 每阶段必须更新本文件、DATABASE_SCHEMA.md、OpenAPI、测试记录，并在验证通过后独立提交。

## 2. 当前工程事实

- 基线单体：Java 21、Spring Boot 3.5.15、MyBatis-Plus、Sa-Token、Redis、Redisson、MySQL、S3、WebSocket、SSE、Spring Scheduling。
- 目标运行时：Java 21、Spring Boot 4.0.8、Spring Cloud 2025.1.3、Spring Cloud Alibaba 2025.1.0.0。
- 目标中间件：Nacos、RocketMQ、Seata AT、XXL-JOB、MySQL 8.4.11、Redis 7.4、SeaweedFS S3、OpenTelemetry、Prometheus、Grafana、Loki、Tempo。原MinIO社区版因归档和后续安全修复中止改用持续维护的SeaweedFS 4.47；S3内网认证、对象读写删除与重建持久化，以及platform临时经营媒体接入均已验收。RocketMQ 5.3.1传输适配器已加入，Broker内网基础运行与持久化恢复已验收，ACL 2.0和Topic白名单映射已验收。XXL-JOB 3.4.2 Admin、platform媒体清理、identity审计Outbox和merchant实时Outbox任务均已在Java 21内网完成故障恢复验收；Loki 3.7.8集中日志、Tempo 3.1.0/Alloy 1.20.1 OTLP接收基础及Gateway到merchant首条真实HTTP Trace已在VM验收，其他服务和跨组件链路继续开发。
- 单体 51 张业务表和全部 REST 行为为唯一业务基线。
- 已建立17个聚合模块（10服务、3公共库、4个有限验证探针）、214项运行时OpenAPI基线、9库通用V1/V2及platform V3、事件持久化组件；网关与identity的消费者能力、管理员认证4项、私有资料3项、管理员查询2项和写治理5项已分项部署验收，Nacos3.1.1注册发现已实测。platform审计查询1项、临时经营媒体3项及消费者媒体上传/删除2项已部署验收（当前identity/platform公开操作累计33项），其余业务迁移未完成。

## 3. 接口状态

### 已实现

| 能力 | 路径 | 证据 |
|---|---|---|
| 消费者认证与账号安全9项子集 | auth及users/me的改密/换绑 | 实际OpenAPI、36项identity测试、22项单体与VM对齐；整个身份域仍开发中 |
| 消费者摘要与签到4项 | users/me、users/{userId}与check-ins | 已有VM验收记录；merchant点评专用消费者会话/摘要范围另经8项Nacos/OpenFeign验证 |
| 消费者私有资料3项 | GET/PUT users/me/profile、PUT users/me/nickname | 21项单体与VM对齐，含并发昵称修改 |
| 管理员认证会话4项 | admin/auth | 21项改密/会话VM对齐；认证审计已接入，实时联动未完成 |
| 管理员内部权威授权 | GET internal/v1/admins/session | 独立服务范围、admin会话与权限、9项VM Nacos/Feign验收 |
| 管理员受控摘要 | GET internal/v1/admins/{adminId} | 独立merchant范围、最小DTO、停用历史账号展示及7项VM Nacos/OpenFeign验收 |
| 管理员只读治理2项 | GET admin/users及admin/users/{adminUserId} | 35项单体与VM对齐，角色、强制改密与停用状态实时检查 |
| 管理员写治理5项 | POST/PUT admin/users及启用、停用、重置密码 | 真实Gateway验收：权限、乐观锁、最后超级管理员保护、会话失效和认证审计一致 |
| 管理员认证审计消息链路 | 原admin/auth操作，无新增HTTP接口 | 16项单体事实对比；identity Outbox→RocketMQ→platform Inbox与审计事实通过，强制重复投递不重复落库 |
| 管理端事件票据与SSE建连 | POST admin/event-tickets、GET admin/events | 13项VM Gateway/Nacos/Feign/Redis/SSE检查通过；票据30秒且只存管理员ID |
| 受限审计接收 | POST internal/v1/audit-logs | 16项VM签名/SQL、真实Feign及跨版本恢复；管理员认证生产端已接入 |
| 管理员审计查询 | GET admin/audit-logs | 23项单体/VM对比，独立platform库和签名Feign权威授权；管理员认证审计已写入 |
| 商户内部权威会话 | GET internal/v1/merchants/session | 独立服务范围、最小DTO、注销即时失效及真实VM Nacos/OpenFeign验收 |
| 点评消费资格权威查询 | GET internal/v1/consumption-eligibility/users/{userId}/shops/{shopId} | trade独立库、单一merchant scope、18项真实签名/SQL/OpenAPI/Nacos检查及首次部署恢复通过 |
| 消费者点评媒体 | POST/DELETE v1/media/images及4项internal点评媒体命令 | 25项platform检查及merchant真实公开链路通过；非空媒体创建、两类提交窗口恢复、依赖停机失败关闭与恢复后续办均已验收 |
| merchant阶段9业务域 | 城市区县、分类、商户认证/账号/头像、入驻审核、员工、门店治理、消费认证点评 | 全部公开路径经真实Gateway/Nacos验收；点评24项对齐、V4和媒体恢复探针通过，跨阶段实时与无人恢复任务单列后续阶段 |
| 商品公开查询首个切片 | GET shops/{shopId}/voucher-products、GET voucher-products/{productId} | 13项product测试及VM实际MySQL、部署OpenAPI、依赖故障、首次版本回滚与恢复通过 |
| 商品媒体公开读取 | GET voucher-products/{productId}/media/{mediaId}/content | 12组VM检查通过：真实S3字节、审核/归属/用途、专用签名范围、依赖故障、回滚恢复与容器隔离 |
| 商户商品只读管理 | GET merchant/voucher-products、GET merchant/voucher-products/{productId} | 14组VM检查通过：真实分页、角色和门店隔离、三库事实、媒体顺序、依赖故障、回滚恢复与容器隔离 |
| 消费者退款申请2项 | POST users/me/refunds、POST users/me/vouchers/{voucherId}/refunds | 单券/订单退款、历史规则快照、幂等、Seata双库提交/回滚、依赖故障及四服务跨版本恢复已完成VM验收 |
| 消费者退款查询3项 | GET users/me/refunds、GET users/me/refunds/{id}、GET users/me/refunds/{id}/timeline | 稳定分页、状态过滤、归属隐藏、时间线、只读性、身份故障及finance跨版本恢复已完成VM验收 |
| 管理端退款查询3项 | GET admin/refunds、GET admin/refunds/{id}、GET admin/refunds/{id}/timeline | `REFUND_MANAGE`、八类审核/执行队列、只读性、身份故障及identity/finance跨版本恢复已完成VM验收 |
| 管理端退款审批与驳回 | POST admin/refunds/{id}/approval、POST admin/refunds/{id}/rejection | 10组VM检查覆盖双库提交/回滚、同订单并发、Outbox、V5、跨库拒绝、夹具清理及跨版本恢复 |
| 商户与管理端退款写入3项 | POST merchant/after-sales、POST admin/refunds、POST admin/refunds/{id}/retry | 已实现；`eb2c66e`10组VM门禁、并发双成功/deadlock 1→1、依赖/MQ恢复、原attempt/渠道键、真实OpenAPI、跨库1142、回滚/当前恢复及夹具清零 |
| 退款渠道执行与结果恢复 | RocketMQ退款唤醒、finance XXL-JOB及POST internal/v1/refunds/results | 11组VM检查覆盖四种渠道结果、过期租约、Seata回滚恢复、Broker中断、重复Inbox、账本和跨版本恢复 |

### 开发中

| 能力 | 路径 | 缺口 |
|---|---|---|
| 商户商品空草稿创建 | POST merchant/voucher-products | 已实现；VM已验证四券型默认值、本地事务与Outbox、RocketMQ恢复、platform Inbox去重、实际OpenAPI及镜像回滚 |
| 兼容验证探针 | compatibility、v3/api-docs、doc.html | HTTP 验证通过，基础设施运行验证待完成；不是业务接口 |
| 单体兼容网关 | api/v1、v1 | 214项精确路由、可信地址、Nacos和identity真实转发通过；限流、跨域、实时连接及其他业务上游待完成 |

### 未实现或未确认

| 能力 | 目标边界 | 状态 |
|---|---|---|
| identity | 消费者认证/账号安全、消费者摘要与签到13项；管理员认证4项、私有资料3项、管理员只读2项、写治理5项及受控管理员摘要已完成；完整资料域待迁移 | 开发中 |
| platform | 审计查询、受限接收、管理员认证审计及商户申请/门店治理审计白名单已实现；审计同步导出已完成VM验收；经营媒体、实时能力和清理任务已分项验收，其他领域媒体待迁移 | 开发中 |
| content | 分区、Feed、动态发布/更新/删除/详情、用户与门店列表、关注、点赞及评论共28项公开操作已完成VM验收 | 已实现 |
| merchant | 商户认证、入驻、员工、门店治理、地域分类、点评、媒体恢复及content专用门店摘要已完成VM验收；入驻申请同步导出已完成VM验收 | 开发中 |
| product | 公开与商户商品、媒体、审核、补贴、主动下架、库存、销量、交易权威能力及商品同步导出均已完成VM验收；单体不存在商户上架接口 | 已实现 |
| trade | 点评资格、订单、关单、主动取消、支付、核销预览、固定二维码、确认核销、次卡递减、撤销、核销收入明细、退款预占、finance正反向账本、Outbox、订单/核销同步导出、管理端与消费者订单列表/详情、消费者券包列表/详情、商户订单列表已完成VM验收；其他核销查询仍待迁移 | 开发中 |
| finance | 运行基线、支付与核销账本、退款全链路、管理端服务费/账本、商户资金、结算查询、T+1生成/首次Mock执行、公开重试、退款/账本/结算导出及核销资金只读批查已完成VM验收；其他服务资源导出待迁移 | 开发中 |
| support | 35项客服HTTP操作、消费者/商户/管理端主链路、附件、审计恢复、SLA刷新与空闲关闭均已完成VM验收 | 已实现 |
| discovery | 店铺发现和展示投影 | 开发中 |

## 4. 架构与数据流

- gateway 是唯一外部入口；identity、merchant、platform、content、product、trade、finance、support、discovery 拥有独立数据边界；roamly-api 仅存放内部 DTO、事件与客户端契约。
- 外部三登录域保持 Sa-Token 语义；服务间使用独立服务身份；每个业务服务继续执行资源归属、角色、门店范围和状态校验。
- trade 编排下单、支付、核销；finance 编排退款与结算。Seata 仅覆盖短数据库事务，外部渠道和消息发送位于事务外。
- Redis 用于会话、锁、限流和短缓存；Caffeine 仅用于低频字典。权威业务判断不依赖最终一致投影。
- Gateway未使用JSON转gRPC过滤器；Spring Cloud Gateway 5.0.3会在该过滤器启用时装配未引入的非shaded gRPC Netty类，因此显式关闭此可选过滤器，避免RocketMQ传递的shaded gRPC实现造成错误兼容判断。
- Outbox 在本地事务内保存；已接通的 identity 审计事件在本域确认后通过 RocketMQ 发布。其他领域仍须遵守 Seata 全局提交后发布；投影、实时刷新、延迟关单和退款执行允许至少一次投递与去重。

## 5. 数据库演进

| 迁移 | 内容 | 状态 |
|---|---|---|
| 服务初始 V1 | 从单体结构真源拆分 51 张表到独立数据库 | 已实现 |
| 服务技术表 V2 | undo log、Outbox、消费去重、命令去重；真实数据库门控验证通过 | 已实现 |
| merchant V3 | 单体已接受开发种子中的城市、区县与门店分类固定字典 | 已实现（VM V1→V3与2/6/16条数据已验收） |
| merchant V5 | 门店发现独立聚合版本，从治理版本回填后由建店、治理和点评事实独立递增 | 已实现（正式V4→V5、空库V1→V5、时间保持及VM事件链路已验收） |
| finance V3 | 完成支付生命周期按订单唯一，覆盖成功、部分退款和已退款状态 | 已实现（VM前向迁移、唯一冲突及旧镜像回退通过） |
| trade V5 | 用户券固化发券时随时退、过期退规则快照 | 已实现（空库迁移、真实发券/退款快照及VM回滚验收通过） |
| finance V4 | 退款单固化申请时商品标题快照 | 已实现（空库迁移、真实退款历史快照及VM回滚验收通过） |
| finance V5 | 同订单退款审核串行协调表 | 已实现（VM前向迁移、当前锁定读、同订单并发、V4旧镜像兼容及当前恢复通过） |
| finance V6 | 商户自然日退款查询索引 | 已实现（VM前向迁移、索引、跨库拒绝、旧镜像兼容与当前恢复通过） |
| finance V7 | 管理端结算批次日期与ID稳定分页索引 | 已实现（VM前向迁移、索引、跨库拒绝、V6旧镜像兼容与当前恢复通过） |
| discovery V1 | 门店与商品展示投影、检查点 | 开发中 |

## 6. 配置与敏感信息

- 公共 application.yml，本地 application-dev.yml，测试 application-test.yml，虚拟机 application-prod.yml。
- 数据库、Redis、Nacos、RocketMQ、Seata、MinIO、服务身份密钥和外部渠道参数仅从环境变量读取。
- 真实 .env 只存在本机或虚拟机受限目录，仓库只保存 .env.example。
- 日志禁止记录密码、JWT、Sa-Token、服务身份令牌、数据库密码、S3 密钥、完整手机号、证件和完整请求体。

## 7. 实施阶段

| 阶段 | 交付内容 | 状态 |
|---|---|---|
| 1 | Git 仓库、开发契约、数据库归属文档 | 已实现 |
| 2 | 单体 OpenAPI、接口与样例基线 | 已实现（冻结单体214项、九服务运行OpenAPI、实施矩阵和已解释契约漂移完成最终绑定） |
| 3 | Boot 4 依赖与最小应用验证 | 已实现（Java 21、Boot 4.0.8、Cloud 2025.1.3、Alibaba 2025.1.0.0；18模块测试、依赖树、实际OpenAPI与鉴权通过） |
| 4 | 中间件 Compose、数据库与账号 | 已实现（MySQL、Redis、Nacos、RocketMQ、Seata、SeaweedFS、XXL-JOB及Prometheus/Grafana/Alertmanager/Loki/Alloy/Tempo健康、持久化与内网隔离通过） |
| 5 | 虚拟机预检、公钥与部署基线 | 已实现 |
| 6 | 事务、身份、事件与去重组件 | 已实现（本期单VM测试版：Outbox/Inbox/命令去重、RocketMQ ACL/重试/DLQ/原eventId重放、Seata提交/回滚/UNKNOWN恢复及受控强杀恢复完成） |
| 7 | 精确路由网关与安全过滤 | 已实现（本期测试版；TLS、多副本与跨主机高可用后续） |
| 8 | 消费者与管理员身份域 | 已实现（三登录域隔离、账号即时禁用、消费者/管理员治理、审计可靠发布与214项最终权限复验通过） |
| 9 | 商户、门店、地域与点评 | 已实现（公开字典、真实定位、认证、账号安全、内部权威会话、公开入驻、批准/驳回、头像公开编排、员工域、门店治理及消费认证点评均已完成VM验收） |
| 10 | 媒体、审计与实时连接 | 已实现（私有媒体、绑定/清理、审计MQ与Inbox、SSE/WebSocket鉴权、跨实例投递、会话失效和敏感信息保护完成VM验收） |
| 11 | 内容与互动 | 已实现（28项实际OpenAPI、八张业务表、跨服务摘要、故障恢复及跨版本回滚通过） |
| 12 | 商品、审核、库存与销量 | 已实现（公开与商户接口、审核补贴、主动下架、库存销量及交易权威能力均完成VM验收） |
| 13 | 店铺发现投影 | 已实现（本期测试版：V3/V4投影、全量bootstrap、商品/门店增量、Seata提交/回滚/UNKNOWN恢复、重复乱序、固定DLQ/受限重放、完整查询与P95均完成VM验收；断电、多Broker/多实例HA、TLS及阶段21不在本阶段完成口径） |
| 14 | 下单、库存预占与关单 | 已实现（订单确认、正式下单、版本化库存预占、订单快照、OrderCreated/OrderCloseScheduled Outbox、15分钟RocketMQ延迟关单、30秒过期扫描、Seata原子返库与OrderClosed均完成VM验收） |
| 15 | 支付、发券与冻结账本 | 已实现（支付准备、finance支付事实、成功支付、冻结账本、trade全局编排、发券、销量、Outbox及支付/延迟关单双向竞态已完成VM验收） |
| 16 | 核销、次卡与撤销 | 已实现（预览、固定二维码、确认核销、次卡递减、撤销、finance正反向账本、Outbox、双库回滚、依赖故障及跨版本恢复均完成VM验收） |
| 17 | 退款、租约与恢复 | 已实现（本期Mock渠道测试版：申请/查询/审核、三项管理来源写入口、数据库绝对租约、事务外执行、重试/人工态、强杀恢复、资金冲回及幂等均完成VM） |
| 18 | 账本、结算与导出 | 已实现（本期Mock渠道测试版：服务费、账本、商户资金、T+1结算、失败重试、强杀恢复与各域导出均完成VM） |
| 19 | 客服与服务等级 | 已实现（单体35项客服HTTP操作集合、八表数据边界、审计恢复、SLA刷新与空闲关闭均已完成VM验收） |
| 20 | 任务与观测 | 已实现（本期单VM测试版：20个XXL-JOB处理器、业务本地调度互斥、十应用指标与Trace覆盖、Prometheus 12目标、Grafana 11面板、Loki日志脱敏、Alertmanager内网路由及唯一Gateway端口均完成终验；外部通知、TLS与多节点HA后续） |
| 21 | 单体与微服务全量对齐验收 | 已实现（本期单VM测试版：214/214公开操作、权限、运行OpenAPI、领域证据、并发、金额及51表边界通过，无法解释的业务差异为0；已解释文档漂移单独保留） |
| 22 | 部署、回滚、恢复与运维文档 | 已实现（本期单VM测试版：校验和备份、独立项目/网络/九卷恢复、当前/上一Gateway镜像回滚恢复、24容器与214项复验及运维手册完成；异机灾备和多节点HA后续） |

## 8. 验收条件

- 功能：对外行为与单体基线一致。
- 权限：消费者、商户、管理员 Token 不可跨域使用；资源与门店范围由所属服务校验。
- 数据：一表一写服务；金额精确到分；账本和审计只追加。
- 接口：网关保持 api v1；内部接口不可从外部访问。
- 兼容：依赖通过 Maven 依赖树、最小启动、OpenAPI 和运行时验证后才可采用。

## 9. 验证记录

| 日期 | 范围 | 命令或证据 | 结果 |
|---|---|---|---|
| 2026-09-18 | 阶段 1 | 单体 schema-init.sql 静态扫描 | 发现并归属 51 张业务表 |
| 2026-09-18 | 阶段 1 | 新工程目录与 Git 初始化 | 通过 |
| 2026-09-18 | 阶段 4 子项 | VM MySQL/Redis健康；9库Flyway；51表全部字段和索引比对；跨库拒绝 | 通过，其他中间件未部署 |
| 2026-09-18 | 阶段 5 | 密钥登录、目录权限、只开放18080、网关/identity真实HTTP及历史版本恢复 | 通过；未删除卷或回退数据库 |
| 2026-09-18 | 阶段 6 子项 | 36张V2技术表、5项真实MySQL事务/幂等/租约测试 | 通过；Seata与RocketMQ未接通 |
| 2026-09-18 | 阶段 8 子项 | 7项业务单测、4项真实运行测试、网关注册登出 | 通过；完整身份域未完成 |
| 2026-10-25 | 阶段 17 管理端退款查询 | 46项finance回归、3项ID补充测试及VM 12组权限/队列/故障/回滚检查 | 通过；查询子项已实现，审核和执行仍未实现 |
| 2026-10-25 | 阶段 17 管理端退款审核本地实现 | `mvn -pl roamly-finance,roamly-trade -am test` | 223项通过（基础设施7项环境跳过）；审批/驳回、双库命令、同订单锁、V5、当前锁定读与Outbox已覆盖，随后10组VM复验通过 |
| 2026-10-25 | 阶段 17 管理端退款审核VM验收 | `docs/verification/finance-admin-refund-decision.json` | 10组检查通过；旧快照缺陷修复后提交/回滚、并发、V5、跨库拒绝、清理和跨版本恢复通过 |

## 10. 决策与风险

### 已确定

- 新工程独立 Git、独立数据库、独立 Redis；单体不修改且不参与双写。
- 使用 192.168.126.129 的虚拟机进行可运行阶段部署测试，Gateway 测试端口为 18080。
- 处理逻辑可服务化、消息化、分布式化；业务逻辑和公开接口暂不改变。

### 待确认

- 阶段 3 的基础文档组合已验证；事务、注册、消息和数据库仍需集成验证。

### 当前风险

- Boot 4 与 Alibaba 周边 Starter 的完整运行集成尚未实测；详见依赖兼容记录。
- 单体初始化 SQL 包含 DROP TABLE，不得作为任何保留数据环境的迁移来源。
- 远程预检已完成，8 GB 内存需要分组限额验证；完整微服务环境尚未部署。

### 实施规范索引

- [实施规则及取舍](docs/IMPLEMENTATION_RULES.md)：消息事务、服务依赖、实际 SSH 账户、失败恢复与分阶段验收。
- [依赖兼容验证](docs/DEPENDENCY_COMPATIBILITY.md)：基础 HTTP 已验证范围和基础设施待验证项。
- [真实业务基线](docs/BASELINE_VERIFICATION.md)：19 项实际 HTTP 样例及数据库资金断言，完整基线待补齐。
- [网关对齐记录](docs/GATEWAY_ALIGNMENT.md)：精确路由、内部入口隔离、身份头过滤和当前缺口。
- [Identity对齐记录](docs/IDENTITY_ALIGNMENT.md)：消费者认证子项、真实运行验收与未完成领域能力。
- [事件持久化记录](docs/EVENT_STORAGE.md)：本地Outbox、Inbox、命令去重、租约和未接通的Seata/RocketMQ适配。
- [逐操作迁移表](docs/baseline/API_ALIGNMENT.md)：214 个实际 HTTP 操作的所有者、状态与 operationId。
- [完整字段及索引基线](docs/baseline/schema.json)：51 张表字段、主键、唯一约束与索引，来源为当前单体 SQL。
- [证据清单](docs/baseline/manifest.json)：源提交、文件哈希、MVC OpenAPI 采集范围；业务运行验证另行记录。
- [Trade对齐记录](docs/TRADE_ALIGNMENT.md)：订单确认只读编排、跨服务权威边界、限购和金额口径、VM验收及后续范围。

### 阶段 1 补充验证及阶段 2 发现

- 已补齐 Maven 父聚合和 11 个模块描述符；目前为 POM 模块，不宣称是可运行服务。`mvn -q validate` 通过。
- `scripts/verify_ownership.py` 对结构真源逐表核对唯一写服务；不使用文档行数代替表归属检查。
- 原单体 `ControllerMappingContractTest` 失败：历史预期清单遗漏平台补贴接口。原仓库保持不变，阶段 2 以实际 Controller 与运行时 OpenAPI 校正快照，并保留失败证据。
- 最初阶段 1 提交只有目录与文档；聚合结构在后续补充提交中完成，此前“阶段 1 完成”的报告不包含 Maven 验证。

### 阶段8账号安全子项（已实现）

迁移换绑手机、修改密码及两个专用验证码接口；保持原路径、错误码、BCrypt和提交后全部会话注销。旧文档200与实际204存在偏差，将由真实请求验证并记录。仅操作identity.user与既有Redis键，无数据库结构变化。

账号安全本地验收：17项测试及编译通过，实际9项OpenAPI、Knife4j、生产文档关闭验证通过；独立单体22项账号安全行为已采集，当前源码SHA部署验收待提交后执行。无新增依赖或迁移。

2026-09-19：e1f1a30已部署VM，仅Gateway开放18080；22项账号安全场景与独立单体逐项一致，证据见docs/verification/identity-security-parity.json。四项账号安全接口子项已实现；身份域整体继续开发中。

阶段6/7/8可信客户端地址（开发中）：Gateway从TCP连接取地址并签名；identity验签、时间窗与Redis重放检查后才替换客户端地址。原始转发头不可授予信任；此凭据只用于入口地址，不授权内部业务命令。

可信地址本地验证：2项签名协议测试、2项网关HTTP测试（覆盖214操作）、18项identity测试通过，compile与dependency:tree通过。真实OpenAPI仍9项、无业务DTO/响应或Flyway变化；新配置GATEWAY_FORWARDING_KEY为必填独立密钥，框架Forwarded头信任显式关闭。

2026-09-19：f47de0d两服务镜像已通过VM健康和22项账号安全回归。真实Gateway入口连续5次更换伪造地址头仍返回401/401/401/401/429，Redis原客户端地址键计数为5，证据docs/verification/gateway-address.json。可信入口地址子项已实现，阶段6/7/8整体仍开发中。Nacos注册中心子项开始开发。

Nacos子项开发中：官方3.1.1发行包SHA256核对通过，配置/HTTP接口根据固定tag官方源码确认。准备独立嵌入式存储与非root内部部署，详细见docs/NACOS_ALIGNMENT.md；Boot4注册及发现尚待真实验收。

Nacos 75ce55a服务端健康、独立命名空间及受限账号HTTP权限验收通过；证据docs/verification/nacos-deployment.json和nacos-authorization.json。Boot4 gateway/identity发现接入开发中，本地测试与依赖解析通过，真实注册待部署。

### 2026-09-19 Nacos发现最终验收

- 服务端75ce55a、Gateway/identity 7cf6a39已部署且健康；真实注册实例各1，namespace=roamly-dev、group=ROAMLY，实际容器没有固定上游覆盖。
- 22项账号安全对齐和真实客户端失败窗口再次通过；Nacos重启后权限/命名空间保留，两客户端自动重新注册，实际业务路由恢复。
- 应用7cf6a39回滚到f47de0d再恢复演练通过；回滚前创建账号仍可用，无数据库降级或数据卷操作。
- 19项identity测试、2项签名协议测试、2项Gateway测试覆盖214路由通过；实际发现运行由VM证据补足，不以默认禁用发现的本地测试代替。
- 阶段3/4/6/7/8仍开发中：Nacos注册中心子项完成，Seata/RocketMQ/Feign服务身份、限流/CORS、其他领域及最终全量对齐尚未完成。

证据：[Nacos发现](docs/verification/nacos-discovery.json)、[Nacos重启](docs/verification/nacos-restart.json)、[应用回滚](docs/verification/identity-rollback.json)、[完整进度和提交](docs/DELIVERY_PROGRESS.md)。

### 内部身份与Feign子项（开发中）

新增identity消费者会话权威校验和受控用户摘要。独立Ed25519服务密钥按caller/keyId绑定白名单与权限；签名绑定接收服务、方法、路径、请求上下文和用户Bearer，短期nonce用Redis原子去重。首个调用方为明确标记的内部验证进程，不冒充已迁移业务域。外部Gateway仍拒绝internal；不改变消费者表状态或9项公开接口。

内部身份本地验收：21项identity测试及1项服务门禁Redis故障测试、1项请求签名篡改测试、2项真实Feign HTTP测试通过；9项公开+2项internal实际OpenAPI已同步。依赖解析OpenFeign5.0.3/Feign13.6.1，真实VM调用待部署，详情docs/INTERNAL_IDENTITY.md。

2026-09-19：90ff159内部身份阶段已在VM验收。一次性OpenFeign探针使用Nacos真实发现、Ed25519签名和独立私钥调用identity；服务权限、字符串ID、注销即时失效、缺失用户404与Gateway internal拒绝通过。证据docs/verification/internal-feign.json；完整管理员/商户身份仍未实现。

### 阶段8消费者摘要与签到子项（已实现）

已完成 `UserController` 的四项公开能力：当前用户摘要、公开用户摘要、今日签到和连续签到。实现只访问 identity 自有 `user` 表及既有 Redis 位图键，保留 `USER_NOT_FOUND`、字符串 ID、上海自然日和重复签到幂等规则；未改变 51 张业务表和 V2 技术表。23项 identity 测试、OpenAPI 运行时校验与编译已通过；提交 `07817d8` 已按 SHA 构建并部署到虚拟机，Gateway 公开接口回归通过，证据见 `docs/verification/identity-user-summary.json`。

### 阶段8管理员认证子项（已实现）

已实现独立 `admin` Sa-Token 登录域、管理员实体和四项 Controller；管理员路由从消费者鉴权拦截器排除，再由 admin 专属逻辑校验。只写 `admin_user`，不共享消费者 Entity/Mapper，不跨库。24项本地测试和 compile 通过；提交 `9bbaf7a` 已部署并通过管理员登录、角色摘要、消费者令牌隔离、注销、停用账号和错误窗口回归，证据见 `docs/verification/identity-admin.json`。

### 阶段8消费者私有资料子项（已实现）

已实现当前资料查询、性别/生日更新和昵称更新三个接口；只读写 identity 的 `user`、`user_profile`，昵称使用 `nickname_updated_at` 条件更新防并发绕过每日限制。头像绑定需要 platform 媒体权威校验，城市偏好需要 merchant 城市权威查询，公开主页统计需要 content/follow 投影，因此本子项不提前实现这些跨服务能力。25项测试全部执行通过（0跳过），1b5ea0d已部署VM，21项资料场景与隔离单体逐项一致。

### 2026-09-20 私有资料真实对齐验收（开发中）

- 新增同一组21项HTTP场景在隔离单体与VM Gateway执行：私有资料字段、更新持久化、无效更新不落库、账号隔离、昵称限频和双请求竞争。单体61530c8已采集通过。
- 原单体未来生日先被Bean Validation拒绝，实际返回400/VALIDATION_FAILED，不是服务内部BIRTHDAY_IN_FUTURE；birthday=null更新保留已有日期，空值字段不出现在JSON中。保持原业务结果。
- 补齐管理员登录公开操作的401 ErrorResult声明；修复测试中对可选附加错误状态的集合判断，同时仍要求完整覆盖单体状态和禁止未允许状态。
- verify_identity_runtime.py：25项测试全部执行且通过，0跳过；包含实际OpenAPI、Knife4j、生产文档关闭、MySQL/Redis和Flyway V2校验。此前普通Maven运行有11项跳过，不能作为这些能力的运行验收证据。VM新SHA部署仍待本次源码提交后执行。

2026-09-20资料最终验收：源码1b5ea0d已部署，21项Gateway场景与单体61530c8一致；22项账号安全回归通过。SSH内网读取已部署OpenAPI，Knife4j、Schema引用、操作ID、安全声明和错误响应校验通过。三项资料操作已实现，阶段8整体仍开发中；见docs/verification/identity-profile.json与docs/openapi/identity-deployed.json。

### 阶段8管理员故障与改密边界（已实现）

对齐原单体Redis失败窗口读写/清理异常的503 ADMIN_AUTH_SERVICE_UNAVAILABLE，以及坏计数清理后重新累计；补充改密旧密码错误、原密码不变、密码复杂度、强制改密标记清除、版本递增和多会话失效验证。只改identity本域处理，不提前引入platform审计或实时服务占位。

管理员边界本地验收：32项测试全部通过、0跳过；新增7项Redis故障/坏计数/HTTP503定点注入，均断言不签发会话。隔离单体21项管理员密码和会话基线通过，已保存docs/baseline/identity-admin-security-samples.json。编译打包、服务边界和Python编译通过；待当前源码SHA部署验收。

2026-09-20管理员边界最终验收：b9e0c3c已部署VM。21项管理员会话/改密用例与单体一致，强制改密标记清除、version只递增一次、两旧会话失效已实测；同时21项资料和22项账号安全回归通过。32项本地测试0跳过，含7项Redis故障注入；未中断共享VM Redis。内网OpenAPI重新采集，5个微服务测试容器健康且仅Gateway公开18080，受限日志无敏感明文。临时启动的隔离单体基线容器已恢复停止状态，保留卷和数据。

### 阶段8管理员只读治理（已实现）

迁移GET /v1/admin/users与GET /v1/admin/users/{adminUserId}。仅PLATFORM_ADMIN持有ADMIN_USER_MANAGE可访问；请求入口权威读取当前admin_user状态，强制改密账号仅可查询本人、改密或退出。筛选、LIKE通配语义、ID升序、页码边界、字符串ID和INVALID_ID/ADMIN_USER_NOT_FOUND保持单体。使用本域参数化JDBC查询替代分页插件，不新增依赖、不读密码摘要、不跨库；新增权限和接口对比验收后再标记已实现。写治理依赖platform审计及实时失效联动，仍未实现。

管理员只读治理本地验收：36项identity测试0失败0跳过，新增4项真实HTTP/MySQL/Redis测试覆盖筛选分页、三种非平台角色、强制改密、动态角色和停用状态、SQL参数绑定、ID错误和页码边界。实际OpenAPI现有22项公开操作，Schema引用和既有契约通过；隔离单体35项查询行为基线已保存，待提交SHA的VM对齐验收。

管理员查询最终验收：4ab4e25已部署VM，35项新增治理读取场景与单体一致；21项管理员认证/改密与22项消费者账号安全回归通过。36项本地测试全执行通过，实际部署OpenAPI、Knife4j、引用、权限和错误响应已核对。两项接口标记已实现，身份域整体仍开发中；写治理、platform审计及实时联动未完成。仅Gateway公开18080；临时单体基线容器已恢复停止并保留数据。

### 阶段6/8管理员内部权威授权（已实现）

新增GET /internal/v1/admins/session?permission=...，调用服务需identity.admin.verify范围和独立签名，管理员需有效admin域Bearer、ACTIVE状态、已完成强制改密且拥有请求权限。权限参数纳入原始查询串签名；仅返回字符串ID、角色与固定权限列表，不含Entity、用户名、密码或Token。调用方仍执行自身资源归属与业务权限规则。新增独立管理员验收调用方，不扩大原消费者密钥权限；接收端合并公钥写入新版本配置文件，原远程.env不覆盖。真实Feign/Nacos及VM验收后再标记已实现。


### 2026-09-20 管理员内部授权本地验收（开发中）

39项identity测试全部执行通过（0失败、0错误、0跳过），覆盖服务范围、签名重放/篡改/过期、必填权限参数、消费者Token隔离、权限变动/停用即时生效及强制改密。4项Feign真实HTTP测试验证查询串签名、最小DTO和503/超时不重试；相关模块compile、Python语法、51表归属与服务边界检查通过。实际OpenAPI为22项公开操作+3项内部操作，新增管理员操作声明ServiceIdentity AND BearerAuth。无新增依赖或Flyway；待提交SHA后部署并完成真实Nacos/Feign管理员探针及既有公开接口回归。


远程验收补充：ff08b10的9项管理员内部Nacos/Feign、消费者内部调用、35项管理员查询、21项管理员安全及22项消费者安全均通过。受限日志发现Nacos客户端默认user.home指向不可写目录，导致日志Appender报错；identity与有限验收探针显式设置Java user.home=/tmp，沿用现有64MB临时内存目录。该日志为开发验收临时诊断，不替代阶段20持久化采集；待修正配置的新SHA部署、日志与回滚复验。


### 管理员内部权威授权最终验收（已实现）

源码`ff08b10`及部署修正`54c7438`已交付，VM当前identity运行`54c7438`。39项identity测试和4项Feign测试全部通过（0跳过）；真实Nacos/OpenFeign的9项管理员检查通过，原消费者调用及双向scope拒绝通过。35项管理员查询、21项管理员认证/改密、22项消费者安全共78项Gateway对比通过。已部署OpenAPI含22项公开操作+3项内部操作，服务签名AND管理员Bearer、最小DTO与Knife4j均已核对。

回滚至上一已验证版本`4ab4e25`再恢复`54c7438`通过，回滚前账号仍可用；恢复后的内部调用和管理员公开接口复验通过。5个既有测试容器健康，只有Gateway公开18080；identity受限日志和两类探针无ERROR，临时会话文件已清理，旧.env和数据卷未覆盖/删除。Nacos客户端改用现有/tmp临时目录，持久化日志与完整观测仍属阶段20待实现。

本子项可供后续platform调用，不代表platform已迁移。下一范围为platform审计接收与原审计查询，再接管理员写治理；实时联动、商户身份、其他业务服务以及Seata/RocketMQ/XXL-JOB保持未完成。证据见`docs/verification/internal-admin-feign.json`、`internal-feign.json`、`internal-admin-operations.json`与`identity-rollback.json`。


### 阶段10审计查询独立服务（开发中）

将platform从POM骨架变为真实Boot4服务，先迁移GET /v1/admin/audit-logs；只读自有operation_audit_log，保持create_time/id倒序、页码、总数、字符串ID与空字段省略。platform使用独立服务密钥通过Feign调用identity，入口以各固定角色共有DASHBOARD_READ检查当前会话/强制改密，参数校验后检查AUDIT_READ，保留单体校验优先级。身份服务不可用明确503、无成功降级，不读取identity库或共享Redis会话。独立数据库账号、Flyway V2、Nacos注册、内部网络部署及远程对比通过后标记已实现；审计接收、事务提交/回滚联动、媒体和实时连接另行开发。


审计查询本地验收：platform已具备独立启动、JDBC自有库查询、签名Feign授权和一项公开接口。23项隔离单体基线已采集，5项platform真实运行测试零失败零跳过，compile/dependency:tree及服务/表归属检查通过。实际OpenAPI已导出；当前VM新SHA部署尚待执行，状态开发中。详细范围和取舍见[Platform审计查询](docs/PLATFORM_AUDIT_ALIGNMENT.md)。


审计时间对齐修正（开发中）：VM逐字段比对发现TIMESTAMP相差8小时。platform取消单体未使用的forceConnectionTimeZoneToSession，沿用单体连接时区设置，并使用JDBC LocalDateTime读取，避免Timestamp转JVM时间。验收保留原SQL时间逐字段断言，不放宽比较；本地测试按本次fixture排序位置读取，兼容保留的历史验收数据。无DDL/OpenAPI结构或权限变化。

本次修正本地验证：5项platform运行测试全部通过（0失败/错误/跳过），compile、dependency:tree、package和51表/服务边界检查通过，实际OpenAPI重新导出且契约无变化。新源码远程验收待部署，不提前标记完成。

VM时间字段已逐项对齐；完整错误响应比对发现容器英文默认locale导致5项校验提示不同。显式配置spring.web.locale=zh_CN，并保留Accept-Language协商；运行测试强制英文JVM验证默认中文提示，原错误码/字段/校验顺序不变。新修正待远程验收。


### 2026-09-20 阶段10审计查询子项最终验收（已实现）

platform运行`56a77af`，identity运行`1a78442`，gateway保持`7cf6a39`。`GET /v1/admin/audit-logs`已通过真实Gateway → Nacos → platform → 签名Feign → identity链路；23项单体对比包含完整错误响应，时间/排序/分页与SQL事实逐字段一致。5项platform运行测试在英文JVM下零失败零跳过，compile、dependency:tree、package、51表归属和服务边界检查通过；实际部署OpenAPI与本地运行导出完全相等。

部署中发现并修复两项差异：TIMESTAMP读取额外会话时区造成8小时偏差；Linux默认locale造成校验提示语言变化。保留单体连接设置与LocalDateTime读取，默认中文同时保留Accept-Language协商；没有放宽对比、改变业务规则或修改既有DDL。

平台停止/启动后21条既有审计记录保持不变，恢复后23项对比通过；6个测试容器健康，Gateway/identity/platform各有1个健康Nacos实例，仅Gateway发布18080，无固定上游覆盖。21项管理员会话及35项管理员查询回归通过，消费者安全22项已随identity公钥配置部署回归通过。受限最近日志无ERROR及敏感头标记，平台凭据权限0600，不持identity数据库或Redis凭据。

这是platform首个验收通过的版本：失败停止路径、停止/启动恢复已实测；跨版本回滚尚未验证，不能当作已完成。审计接收、业务提交/回滚结果投递、管理员写治理联动、媒体及实时连接未实现，阶段10整体仍开发中。证据：`docs/verification/platform-audit.json`、`platform-deployment.json`、`platform-operations.json`及`docs/openapi/platform-deployed.json`。

公钥合并后的回归补充：9项管理员内部Nacos/Feign检查、原消费者内部签名调用和双向scope拒绝均通过，探针临时会话凭据已移除。审计查询按独立服务身份运行，未新增公开探针端口。


### 阶段10审计接收与幂等（已实现）
新增POST /internal/v1/audit-logs，仅受信服务的platform.audit.identity范围可提交ADMIN/ADMIN_USER的既有身份域审计动作；不依据当前用户会话授权历史审计，允许原失败登录的空actorId。正文、幂等键、追踪和目标纳入签名，拒绝XID及外部Bearer。自有command_deduplication按caller+AUDIT_APPEND+key保存规范请求指纹与字符串auditId，和operation_audit_log追加同事务提交；同键异内容409，业务写失败一起回滚。
防重放复用自有command_deduplication的独立INTERNAL_REQUEST_NONCE类型，短独立事务插入nonce；每次按caller清理超过65秒的最多100个nonce，不删除AUDIT_APPEND业务幂等记录。不增加Redis权限或DDL，Flyway仍V2。来源事件/业务事务结果必须由后续生产端确定；本阶段不声称业务审计投递完成。

本地验收：11项platform真实HTTP/MySQL运行测试全部执行通过（零失败/错误/跳过），含6项接收端事务/并发/防重放测试；实际OpenAPI重新导出，公开查询与内部命令分别声明权限。compile、dependency:tree、package、Python编译及51表/服务边界检查通过。jakarta.validation-api解析3.1.1，由现有BOM管理。VM提交SHA验收待执行，接收端仍开发中。


### 审计接收子阶段最终验收（已实现）

源码`f01e1f0`已部署。11项platform真实HTTP/MySQL运行测试零失败零错误零跳过；其中6项新增测试覆盖签名/正文/上下文、scope、6并发幂等、内容冲突、500字校验、业务写后故障回滚与nonce存储503。实际OpenAPI已从本地和部署容器分别导出；声明必要签名头、内部ServiceIdentity和400/401/403/409/413/415/500/503，不改变公开查询权限。

VM通过16项签名接收/SQL检查及5项真实Nacos/OpenFeign检查，原23项公开审计查询与单体一致。虚拟机只信任独立验收调用方的身份域scope，生产identity尚未接入。审计请求必须在生产端事务结果确定后调用，本阶段不验证或宣称业务提交/回滚投递完成。

跨版本演练：恢复已验收的`56a77af`并比对运行镜像及实际旧OpenAPI，再恢复`f01e1f0`。57条原审计事实所有字段完整保留，同一命令重新签名后返回原回执；恢复后23项公开查询对比通过。6个容器健康，仍只有Gateway 18080公开；最近受限日志无ERROR/敏感头标记，未降级数据库或删除数据卷。旧版本没有接收接口，后续生产端须在回滚期间保留待投递命令。

证据：`docs/verification/audit-ingestion.json`、`audit-feign.json`、`platform-rollback.json`、`platform-runtime-tests.json`、`platform-audit.json`及`docs/openapi/platform-deployed.json`。生产端审计记录、提交/回滚转换、可靠投递与失败不影响业务、商户/其他领域scope、媒体和实时仍待开发；阶段10整体继续开发中。


### identity管理员认证审计生产与恢复（已实现）
迁移原ADMIN_LOGIN、ADMIN_LOGOUT、ADMIN_PASSWORD_CHANGE的审计调用位置与内容。业务事务结束后按最终结果生成不可变AuditAppendCommand，在identity自有REQUIRES_NEW事务保存event_outbox。回滚将SUCCEEDED改为FAILED/业务事务已回滚，已有失败原因保留，截断500字符；保存失败只记脱敏错误，不改变业务返回。
HTTP Outbox适配器仍作为兼容回退，仅领取producer=roamly-identity、eventType=AdminAuditRecorded的已提交事件；VM当前由RocketMQ适配器领取同一事件并在Broker接受后确认，网络发送位于事务外，使用事件ID作为稳定消息Key。租约失效不可确认，Broker故障保留重试。platform专用消费者Inbox和死信能力已在后续子项实现；identity已迁入XXL-JOB，每5秒有限投递20条，原@Scheduled在该模式下不创建。已持久化命令可恢复；进程在业务完成与afterCompletion保存之间退出，或本地保存失败仍有原单体同类缺口，不宣称零丢失。
不写platform事实表、不变更Flyway，仍V2。新的identity生产私钥与平台receiver公钥配置采用新文件，既有.env不覆盖。

本地验收：identity原39项及新增7项测试均已运行通过（新增第4项publisher用例单独复验），4项Feign与8项基础设施测试通过，零跳过。隔离单体16项认证/审计场景、14条审计事实基线采集通过；实际identity OpenAPI重新导出且无操作/响应结构变化。compile、dependency:tree、package及边界检查通过；VM验收已完成，见下节。


### 管理员认证审计生产子阶段最终验收（已实现）

identity与platform运行`0e95a8f`，Gateway保持`7cf6a39`。ADMIN_LOGIN、ADMIN_LOGOUT、ADMIN_PASSWORD_CHANGE已由真实identity请求产生，经本域Outbox和独立Nacos/OpenFeign服务身份投递到platform，包含改密事务成功和回滚。16项单体/微服务共同场景中的14条审计事实逐字段语义一致，未记录原始用户名、密码或Token。

本地46项identity测试、4项Feign与8项基础设施测试通过且零跳过；实际OpenAPI重新读取，identity仍22项公开+3项内部、platform仍1项公开+1项内部，公开契约无变化。编译、依赖树、打包、Python编译、51表归属与服务边界通过；Flyway保持V2。

VM的5项故障恢复验证通过：platform停止时管理员登录仍成功，Outbox保留失败尝试；identity重启后保留同一事件和会话；platform恢复后自动确认；仅对当次fixture模拟本地回执丢失并重投，平台仍为原auditId及一条事实。身份服务还回滚至上一已验证`1a78442`再恢复`0e95a8f`，原账号保持可用。22项消费者安全（部署时）、21项管理员会话、35项管理员查询、23项审计查询对比均通过。

实际生产私钥/受信公钥与单一platform.audit.identity范围已核对；Gateway/identity/platform均通过真实Nacos发现，无固定平台地址覆盖或跨服务库凭据。待投递审计为0，6容器健康，仅Gateway18080公开，受限最近日志与私钥泄露检查通过。临时单体基线依赖已停止，数据卷和原单体仓库未修改。

限制保持明确：VM当前identity管理员审计使用RocketMQ Outbox生产端，platform专用消费者Inbox及业务刷新跨实例分发已在后续子项实现；HTTP仅保留兼容回退。XXL-JOB Admin与identity投递任务已实现，完整观测及其他业务域事件生产仍待迁移；afterCompletion本地保存前崩溃或保存失败仍保留原单体同类缺口，不承诺零丢失。其他业务域与完整资料仍未完成，阶段8/10/20整体继续开发中。

证据：`docs/verification/identity-audit.json`、`identity-audit-operations.json`、`identity-audit-tests.json`、`identity-rollback.json`及既有接口回归文件。


### 2026-09-26 RocketMQ基础部署与恢复（已实现）

源码`92dd3c0`在VM运行。官方5.3.1发布ZIP经过SHA512核验，使用固定Java21镜像摘要、Git SHA标签和实际镜像ID部署。NameServer/Broker非root、只读根文件系统、独立存储日志卷、无主机端口。真实Broker注册、合法测试Topic、SEND_OK、按Key查询、两容器重建后同一消息ID/队列/偏移恢复通过。既有6容器ID不变，8容器健康，仅Gateway18080；网关readiness=200、消费者/审计未认证=401、internal=404。

本次仅部署配置和脚本变化，无Java依赖、OpenAPI、Flyway或业务规则变化。Python语法、51表唯一归属、服务边界和diff检查通过；无需重新生成业务OpenAPI或重跑未变化Java模块。证据见`docs/verification/rocketmq-deployment.json`与`rocketmq-runtime.json`；前者记录部署瞬间，后者记录后续恢复验收。

阶段4/6/20整体继续开发中。既有审计仍使用HTTP Outbox；Topic逻辑名到物理名的传输映射、ACL、真实生产消费、重复/乱序/死信与延迟任务、Seata、XXL-JOB未完成。只实测保留卷的正常容器重建，未实测断电、强杀、多副本或跨版本MQ回滚；单机SYNC_FLUSH不等于高可用。


### RocketMQ ACL 2.0与真实适配器（开发中）

新增有限内部探针，使用RocketMQ 5.3.1官方ACL 2.0。Broker启用认证及授权，独立管理、内部客户端、验收发送与验收消费凭据；业务服务暂不持有Broker凭据。发送账号只发布roamly-domain-event，消费账号只读该Topic及roamly-verification-consumer组，默认拒绝其他资源。物理Topic白名单映射在传输层完成，不改写历史Outbox。真实权限、消息信封、重启恢复及泄密检查全部通过前保持开发中；不提前切换HTTP审计。


### 2026-09-26 RocketMQ ACL 2.0与适配器验收（已实现）

Broker使用5.3.1 ACL 2.0无白名单绕过，管理、内部、发送、消费账号分离，权限按物理Topic和消费组最小授予；凭据只在VM私有目录首次生成，漂移拒绝覆盖。传输层将五个逻辑Topic映射为合法连字符Topic，未知名称直接拒绝，并保留Interrupted状态。

有限探针复用实际RocketMqEventTransport，真实验证映射发送、完整事件信封读取、匿名/错误签名/跨Topic/跨组/反向读写/管理权限拒绝；Broker与账号策略重建后再次通过，旧消息ID/队列/偏移保持，应用容器未重建，仅Gateway18080。证据见`docs/verification/rocketmq-acl.json`；部署证据更新为ACL启用。

本子项无业务数据库、Flyway、公开OpenAPI变化；6项传输测试零失败零跳过，probe package、依赖树、Python语法、51表归属、服务边界通过。未接入通用Outbox发布器或业务消费者，未验证NameServer客户端鉴权、TLS、业务去重、延迟/死信、断电和跨版本回滚。


### identity审计RocketMQ生产发布器（已实现）

IdentityAuditPublisher增加显式`ray.audit.transport=rocketmq`分支，复用同一Outbox租约和eventId，实际发送由ACL角色`roamly-identity-audit`完成；SEND_OK后确认，异常沿用重试，HTTP为默认兼容路径。新增RocketMqIdentityConfiguration只在该配置启用时创建生产者，业务请求不等待platform HTTP。真实管理员业务、Broker故障重试与platform事实对齐已在后续VM验收，投递唤醒也已迁入XXL-JOB。


### 2026-09-26 identity 审计 RocketMQ 生产与故障恢复（已实现）

identity 保留原管理员认证业务规则、公开接口、错误码和审计载荷，仅替换处理通道：同一 `event_outbox` 事件在 `RAY_AUDIT_TRANSPORT=rocketmq` 下使用 ACL 发送账号发布到逻辑 `roamly.domain-event` 对应的物理 Topic `roamly-domain-event`，Broker 接受后才确认 Outbox；失败沿用租约和 attempts 重试。HTTP 适配器代码仍保留，未与 RocketMQ 双通道领取。

本地验证：全部 Python 脚本语法检查通过；identity 相关发布器 5 项测试通过。VM 验证：真实 Gateway 管理员登录产生事件并被 RocketMQ `queryMsgByKey` 查询；停止 NameServer/Broker 后再次登录，事件保持未确认且 attempts 增长；恢复后同一事件确认并可查询。证据：`docs/verification/identity-rocketmq.json`、`docs/verification/identity-deployment.json`。

边界：该生产端验收之后，platform消费者、Inbox去重和审计落库已在后续`988e2cc`子项实现并真实验收；延迟消息、死信重放、NameServer客户端鉴权、TLS、断电/强杀、多副本和跨版本回滚仍未验证。数据库仍为V2，无新增业务表或跨库写入。

### 2026-10-14 platform 审计 RocketMQ 消费与重复投递（已实现）

platform使用专用`roamly-platform-audit`消费组和仅含domain-event Topic/自身Group的ACL权限；Broker关闭自动建组，因此bootstrap显式注册消费组。共享Topic按Tag跳过无关事件，目标事件再校验eventType和producer。`JdbcInbox`在本地事务中同时提交`event_consumption`与既有`operation_audit_log`追加动作，成功提交后才确认消息。

本地platform与探针模块测试、打包和Python语法检查通过。VM真实管理员登录事件完成Outbox→Broker→Inbox→审计事实；仅重置该fixture的Outbox投递状态后，同一eventId第二次发送，attempts从1增至2，Inbox和审计事实均保持1条。ACL重建验收、23项审计接口对齐、实际OpenAPI和容器健康同时通过。证据：`docs/verification/platform-rocketmq.json`、`platform-deployment.json`和`rocketmq-acl.json`。

本子项不改变公开HTTP、业务规则、Flyway或51表归属。死信重放、消费失败达到上限后的人工处理、Seata全局事务、断电/强杀和跨版本Broker回滚仍未实现。

### 2026-10-14 platform 审计有限重试与固定死信（已实现）

platform审计消费者最多重试3次；达到上限后由独立只写账号将原body、event key、原Topic/Tag和脱敏失败类型发布到`roamly-dead-letter`。只有死信获得`SEND_OK`才确认原消息，死信发布失败继续重试。消费账号不获得死信写权限，死信账号不获得业务Topic读取权限。

VM隔离毒消息真实经历重试并在固定死信Topic可查询且仅一条，platform `event_consumption`没有该key；随后同一镜像再次通过正常审计消费和相同eventId重复投递去重。证据：`docs/verification/platform-dead-letter.json`、`platform-rocketmq.json`和`rocketmq-acl.json`。人工重放、保留策略、告警、最终重试时断电和其他业务消费者仍未实现。

### 2026-10-14 受限死信人工重放（已实现）

运维重放工具使用独立账号，只能读取`roamly-dead-letter`及自身消费组、写入`roamly-domain-event`；无管理权限、数据库凭据或外部HTTP入口。重放前拒绝重复key、未知原Topic/Tag、错误事件类型、非identity生产者以及eventId与key不一致；通过后原body和eventId不变。

VM为真实测试管理员生成合法死信信封，首次重放产生一条Inbox与审计事实；第二次显式重放可在Broker查询到第二条相同key消息，但platform仍各一条，证明业务幂等继续生效。证据：`docs/verification/dead-letter-replay.json`。审批工作流、保留/告警、其他事件类型及重放中断恢复仍未实现。

### 2026-10-14 Seata 2.5.0 协调器部署（已实现）

Alibaba 2025.1.0.0 BOM实际解析Seata Client 2.5.0，服务端固定为相同版本。官方服务端镜像仅作为发布内容来源，最终容器运行在已验证Java 21基础镜像；MySQL Connector 9.7.0按固定SHA256加入外部驱动目录。协调器使用独立`roamly_seata`库、账号和官方五张系统表，业务账号与协调器账号双向跨库访问均被拒绝。

VM真实验证一个健康Nacos注册实例、无主机端口、UID/GID 10001、只读根文件系统、Java 21、数据库存储及容器重启后注册/系统表恢复。当前共9个健康容器，仍仅Gateway公开18080，readiness通过。证据：`docs/verification/seata-deployment.json`和`seata-runtime.json`。

本子项只完成事务协调器运行底座，不代表任何业务已使用全局事务。双分支成功、失败回滚、协调器超时回滚、全局结果查询和Outbox严格协调已由后续子项实现；进程强杀/网络分区恢复、业务完成钩子及下单/支付/核销/退款编排仍未实现，阶段6继续开发中。

### 2026-10-14 Seata 双资源 AT 验收（已实现）

一次性Java21探针只连接`roamly_seata_probe_a/b`两个专用验证库，各库独立账号、`probe_entry`和`undo_log`，不持业务库凭据且不开放端口。成功场景的两条记录均由100变为101；第二资源执行不存在表的SQL后触发全局回滚，两条记录均从阶段一的201恢复为200。两个`undo_log`最终为0，协调器`global_table`、`branch_table`、`lock_table`最终为0。

真实状态时序显示：同步提交返回`Committed`，紧随其后的查询先见`AsyncCommitting`，最终为`Finished`；同步回滚返回`Rollbacked`，同XID查询仍可持续`Rollbacking`，协调器约60秒后才清理完成。因此进行中、`Finished`、`UnKnown`或查无记录均不得单独转换为Outbox提交证据。证据见`docs/verification/seata-transactions.json`。

该子项证明两个AT资源的提交与SQL失败回滚，不代表服务间HTTP传播、业务状态机、超时/进程崩溃恢复或Outbox全局结果适配已完成。阶段6继续开发中。

### Seata 全局结果严格策略（已实现）

`SeataGlobalOutcomeResolver`只把带持久证据的`COMMITTED`映射为Outbox提交，只把`ROLLBACKED`和`TIMEOUT_ROLLBACKED`映射为取消；一个XID可一次解析同一全局事务产生的多条Outbox。进行中、失败、`FINISHED`、`UNKNOWN`、`NOT_FOUND`和查询失败均保持`UNKNOWN`，不调用Outbox更新。已解析XID不能被后来的冲突结果改写。

5项单元测试覆盖全部状态集合、重复解析、多事件同XID、证据必填和255字符上限。当前尚无生产Seata查询器或事务完成钩子调用该策略，不能宣称Outbox全局结果适配已接通。

### Seata 结果查询协调基础组件（已实现）

共享基础设施新增无Seata编译依赖的状态来源接口和结果协调器。服务本地适配器提供Seata状态名，协调器统一映射2.5.0全部21种状态；只有明确提交或明确回滚生成带观测时间的证据并调用既有Outbox解析器。`Finished`、进行中、失败、未来未知状态和查询异常全部保持，异常诊断只保留类型。

新增5项单元测试，与严格解析器合计10项通过；真实双资源探针使用同一状态来源和映射，SHA镜像VM复验通过。真实`roamly_platform` InnoDB联调验证提交证据落库并可领取、超时回滚取消、查询失败保持`UNKNOWN`；全套基础设施25项测试零跳过。协调器真实超时回滚已由后续探针完成；业务完成钩子和周期恢复任务尚未接入，阶段6整体继续开发中。

### Seata 双资源超时恢复（已实现）

专用探针第三组两资源记录在1秒全局超时后不由客户端主动提交或回滚。VM的`274f06e` SHA镜像真实看到查询从`Begin`进入清理后的`Finished`，两库均从301恢复为300，两个`undo_log`及协调器全局/分支/锁活动行均清零。探针不持业务库账号、不开放端口；9个既有容器健康且仍仅Gateway公开18080。该结果不覆盖进程强杀、网络分区或多协调器故障切换。

### Seata UNKNOWN 批量恢复基础组件（已实现）

`JdbcOutbox`按最小事务年龄、最多100个不同XID有限扫描；扫描不锁定业务行，多实例重复工作由既有`global_outcome='UNKNOWN'`条件更新隔离。`SeataOutboxOutcomeRecovery`只汇总提交、回滚、保持和已被其他实例解析的数量，调度频率与告警仍由服务负责。提交`7ee4274`在真实platform InnoDB上通过28项基础设施测试且零跳过：同XID两事件只查询一次并一起释放，回滚取消，Begin保持，重复解析不覆盖。基础组件已实现；业务服务、XXL-JOB和告警接入仍未完成。

### 2026-10-14 platform临时经营媒体（已实现）

platform已实现单体原有三个公开接口：临时图片上传、商户鉴权读取和临时删除。外部Bearer只由merchant权威内部接口解析；platform不读取merchant库或共享会话。图片保持10MiB、320至8192像素、JPEG/PNG/WebP内容与扩展名一致等规则，业务ID仍返回字符串，临时有效期保持24小时。

对象写入和删除均在数据库事务外执行：上传先写私有S3对象再以单条短事务保存`roamly_platform.business_media_asset`，数据库失败时补偿删除；删除先在行锁事务中推进`TEMPORARY→DELETED`，提交后删除对象，成功后清除重试标记。不会把文件调用纳入Seata。25项隔离单体基线、7项媒体单元测试及11项platform真实MySQL/HTTP/OpenAPI测试通过；AWS SDK for Java 2使用当前2.55.14版本，实际OpenAPI已包含三个接口并固定各自响应状态集合。

提交`882b7b5`已定向部署VM。真实Gateway的25项场景与隔离单体逐项一致；有效图片经platform写入SeaweedFS后可逐字节读取，私有缓存和内联下载头一致，删除后数据库为`DELETED`且重试标记清空，签名S3读取确认对象不存在。11个容器健康且只有Gateway公开18080，platform只读根文件系统且最近日志无ERROR/FATAL。证据见`docs/verification/business-media.json`、`platform-deployment.json`、`seaweedfs-deployment.json`及`docs/openapi/platform-deployed.json`。

申请媒体续租/绑定、merchant公开入驻媒体编排及公开头像编排已在后续子项完成VM验收；头像准备绑定与提交后释放旧头像也已完成platform VM验收。商品媒体公开读取已通过专用范围、归属检查、私有对象字节及故障恢复VM验收；商品媒体绑定命令和跨商户写入仍未实现。详细边界见`docs/PLATFORM_MEDIA_ALIGNMENT.md`和`docs/PRODUCT_MEDIA_ALIGNMENT.md`，阶段10整体继续开发中。

### 2026-10-14 platform申请媒体内部命令（已实现）

platform已实现入驻草稿引用校验与续租、提交绑定和有序权威快照三个内部接口。调用方固定为具有`platform.media.application`范围的merchant服务身份；签名绑定方法、精确路径、请求ID、追踪上下文、幂等键和实际JSON正文，不接受外部Bearer或未参与的`TX_XID`。

续租和绑定使用`JdbcCommandDeduplication`，命令回执与媒体状态在platform本地事务内一同提交。媒体按ID升序加锁并在修改前完成整组校验；过期、跨商户、用途不符、重复引用或已绑定其他业务时整组失败。相同幂等键及相同指纹返回首次快照，相同键及不同指纹返回稳定409。OpenFeign客户端禁用自动重试且不传播用户凭据。

本地platform 26项测试、clients 6项测试通过；真实MySQL/HTTP/OpenAPI的12项集成测试零失败，覆盖续租、绑定、安全重放、指纹冲突、有序快照和失败回滚。提交`fb39fc0`已定向部署VM，merchant专用服务身份、10项内网命令检查、Gateway双路径隔离、11容器健康、仅18080公开、只读platform和受限日志全部通过。证据见`docs/verification/platform-media-commands.json`。

本子项标记已实现；merchant公开入驻已在后续子项完成VM部署和真实链路验收，但崩溃窗口自动收敛尚未完成，阶段9与阶段10整体继续开发中。详细边界见`docs/PLATFORM_MEDIA_COMMANDS.md`。

### 2026-10-14 platform申请私有媒体内部读取（已实现）

新增`GET /internal/v1/business-media/applications/{applicationId}/media/{mediaId}/content`，只允许merchant媒体服务身份签名调用。platform先验证媒体为`BOUND`、绑定对象为请求中的`MERCHANT_APPLICATION`、用途为营业执照或经营图，再从私有S3桶读取；返回二进制、权威MIME类型、长度和内联文件名，不暴露桶名、对象键或S3凭据。对象存储故障明确返回503，Gateway继续拒绝根路径和`/api`兼容路径下的全部内部请求。

OpenFeign客户端只接受精确正整数路径的签名GET，不携带幂等键、用户Bearer或`TX_XID`；原三个媒体POST能力保持固定白名单。platform 7项媒体单元测试、clients 3项真实HTTP测试及platform 13项真实MySQL/HTTP/OpenAPI测试通过；实际OpenAPI新增`InternalMediaController_applicationContent`、`ServiceIdentity`和`image/*`响应。

`102eccb`已定向部署VM，真实内网签名GET完成归属校验后对缺失对象稳定返回`OBJECT_STORAGE_UNAVAILABLE`，Gateway根路径和`/api`兼容路径均为404；原23项platform查询、16项审计接收、25项经营媒体和6项商户审计检查继续通过。回滚至`d9dfd7e`并恢复当前镜像后，审计事实、幂等回执、V2数据库、健康和仅Gateway公开18080均保持。本内部能力标记已实现；实际已绑定对象成功字节读取已由后续merchant公开接口在VM端到端验收。

### 2026-10-14 merchant公开入驻（已实现）

merchant已接入`GET/PUT /v1/merchant/application`与`POST /v1/merchant/application/submission`。字段校验、七日营业时间、城市区县和二级类目校验、申请乐观锁、账号与申请状态机、提交幂等键及字符串Long保持单体规则。媒体摘要只来自platform权威快照，merchant不读取或写入platform表。

草稿本地变更只有在platform续租成功后才提交；提交先以派生的稳定内部幂等键绑定媒体，再在merchant本地事务中同时推进申请和账号为`PENDING`。远程失败会回滚merchant事务，相同外部幂等键安全重放，不同键返回原冲突。隔离单体与本地微服务真实MySQL/Redis/platform/Gateway执行同一组23项场景并逐项相等；merchant 39项、clients 6项测试通过，实际OpenAPI三条路径、响应集合、Bearer和必填幂等头通过。

提交`5d748f3`已按Git SHA构建并定向部署VM。真实Gateway再次执行23项入驻场景，认证、账号安全和地域链路同时回归；11个正式容器健康且仅Gateway公开18080，merchant根文件系统只读、服务身份文件为0600，最近受限日志无`ERROR`/`FATAL`或凭据标记。回滚到`1b8be14`并经Gateway验证后已恢复`5d748f3`，恢复后23项场景再次通过。

本子项标记已实现。platform绑定成功后、merchant本地提交前若进程崩溃，只能由相同公开请求重试向前恢复，自动扫描或Seata全局收敛尚未实现；管理员审核建店和驳回后重编辑已由后续子项完成；崩溃窗口自动收敛仍未实现，因此阶段9与阶段10整体继续开发中。证据见`docs/MERCHANT_APPLICATION_ALIGNMENT.md`和`docs/verification/merchant-application.json`。

### 2026-10-15 platform商户头像两段式内部命令（已实现）

新增头像准备绑定和旧头像释放两条签名内部命令。准备阶段只在platform本地事务绑定新头像，不删除merchant当前仍引用的旧头像；merchant账号引用提交后才能调用释放命令。释放命令校验新头像仍绑定到同一账号，再把有效旧头像标记`DELETED`；S3删除位于事务外，失败保留清理重试标记。

命令回执复用`command_deduplication`，相同键重放返回首次结果，同键异载荷返回稳定冲突，失败命令不留回执。新`merchant-media-v2`服务身份增加独立`platform.media.merchant-avatar`范围，同时保留旧v1申请媒体公钥，避免已部署merchant在凭据切换期间中断。实际OpenAPI新增两个`ServiceIdentity`操作；本地真实MySQL/HTTP/OpenAPI测试中platform 14项、clients 3项通过。

`876ce7a`已定向部署VM。18项内网检查覆盖申请媒体原能力、头像准备/释放重放、准备阶段保留旧头像、真实S3对象删除、清理标记清除和Gateway双路径隔离。回滚到`c51b3c8`时两条新路径从实际OpenAPI消失，审计事实和命令回执保持；恢复后18项检查再次通过，11个容器健康且仍只有Gateway公开18080。本platform前置子项标记已实现，并已由后续merchant公开`PUT /v1/merchant/account/avatar`投入使用。详细见`docs/MERCHANT_AVATAR_ALIGNMENT.md`。

### 2026-10-15 merchant公开头像替换（已实现）

merchant源码已接入`PUT /v1/merchant/account/avatar`。请求继续只接受十进制字符串`mediaId`，使用merchant Bearer，成功返回完整账号资料；隔离单体22项真实场景确认不存在、用途错误、跨账号、首次绑定、重复已绑定媒体409、二次替换、旧对象隐藏和新对象字节规则。

微服务按账号级Redis令牌锁串行：先调用platform准备命令，再在merchant本地事务中条件更新账号头像和版本并追加确定性`MerchantAvatarChanged` Outbox，提交后调用platform幂等释放旧头像。释放成功后复用本地`command_deduplication`保存回执；本地已提交但回执缺失的相同请求只继续释放，已有回执的重复请求保持单体`BUSINESS_MEDIA_EXPIRED`。没有新增Flyway、跨库SQL、共享Entity或远程事务。

merchant 67项本地测试、Controller校验、Python语法、服务边界和51表唯一归属检查通过。`76b88e7`已按Git SHA定向部署；22项头像场景与单体逐项一致，实际OpenAPI包含原operationId、Bearer、请求Schema和200/400/401/403/404/409/500/503响应。

VM故障注入验证准备已提交但merchant未提交、本地引用与Outbox已提交但释放未完成两处窗口均可由相同请求向前恢复；两个并发替换串行收敛到一个`BOUND`媒体，旧媒体均为`DELETED`。platform停机时新替换明确返回503，恢复后相同媒体成功绑定。回滚到`6c3cd21`确认新路由缺失，再恢复`76b88e7`后业务行数、V3、健康和仅Gateway公开18080保持，恢复后故障探针再次通过。本子项标记“已实现”；后台无人重试自动扫描与merchant通用Outbox发布器留待阶段20。

### 2026-10-15 merchant员工域（已实现）

隔离单体真实MySQL/Redis已完成33项员工域场景，覆盖员工列表、60秒六位邀请、签发幂等指纹、有效邀请冲突、接受错误限流、账号与门店原子绑定、接受重放、撤销、跨门店隐藏、员工停用和会话失效。样例只记录状态码、业务错误码和脱敏结构断言，不保存手机号、Token或邀请凭证。

真实基线同时确认单体“启用员工”存在持久化缺陷：实体更新忽略值为`null`的停用字段，数据库检查约束拒绝`ACTIVE`与残留停用字段的组合，公开接口返回500。微服务以条件更新显式清空字段，实现Controller契约和Service既有业务意图；该项作为处理修复单独验收。

实现已接入六条原公开路径、邀请实体/Mapper、业务服务和HMAC配置。员工接受只使用merchant自有账号、申请及邀请表并在同一本地事务提交，不需要Seata或跨服务调用；签发响应明文仅在Redis保留60秒，数据库只有摘要。83项merchant测试通过，真实VM MySQL/Redis运行验证32项与单体一致，启用缺陷修复单独返回200；实际OpenAPI和Knife4j通过。

提交`ae07246`按Git SHA定向部署后，完整merchant套件和33项员工场景经Gateway/Nacos通过。回滚至不含员工路径的`76b88e7`再恢复`ae07246`，新增路由的缺失/恢复、认证保护、业务行数、健康、V3和仅Gateway 18080公开均符合预期，未执行数据库降级或卷删除。本子项标记“已实现”；阶段9仍因门店治理与点评未完成保持“开发中”。

### 2026-10-15 管理端门店治理（已实现）

下一子项迁移管理端门店列表、详情、停用和恢复四条原公开路径。已确认停用只联动当前活动账号，恢复只激活`disabled_source=SHOP_SUSPENSION`的账号，员工治理或账号治理造成的停用必须保留；门店和账号修改在merchant本地事务中完成，会话失效、platform审计与实时刷新在提交后执行。

微服务已实现四条原公开路径：列表只读merchant自有门店、账号、地域和类目；停用/恢复在merchant本地事务锁定门店与受影响账号，提交后注销会话并以稳定键追加platform审计。相同治理键与指纹可重放补齐提交后动作，不同载荷冲突；没有跨库SQL、共享Entity或新增Flyway。92项merchant测试通过，本地进程和VM Gateway各执行27项场景，均与隔离单体逐项相等；实际OpenAPI、Knife4j、Bearer、幂等头格式及错误响应通过。`e00d3e1`已定向部署，回滚`ae07246`确认旧版路由404后恢复当前镜像，业务计数、V3、健康、只读根文件系统和仅Gateway 18080公开均保持；恢复后完整套件与27项场景再次通过。本子项标记“已实现”；实时刷新属于阶段10剩余能力，不影响当前单体业务结果对齐。详细边界见`docs/MERCHANT_SHOP_GOVERNANCE_ALIGNMENT.md`。

platform审计前置已实现：`platform.audit.merchant`精确加入`SHOP_SUSPENDED / SHOP`和`SHOP_ACTIVATED / SHOP`，共享内部DTO及实际OpenAPI增加`SHOP`对象类型。服务层仍按调用方、动作和对象类型联合授权，申请/门店对象交叉组合、identity反向调用及任意未登记动作均失败关闭。真实VM MySQL上的14项HTTP测试零失败零跳过；`1ab903d`部署后8项生产身份/SQL检查通过。回滚`876ce7a`时旧版明确拒绝`SHOP`且零写入，恢复当前镜像后单事实/单回执、健康、V2及仅Gateway 18080公开保持。本前置能力标记“已实现”，门店四条公开能力仍在开发中。

### 2026-10-15 消费认证点评（已实现）

已固化四条原公开路径的24项隔离单体真实场景：公开列表、门店状态、分页排序、消费者认证、真实核销资格、最近核销券快照、每店唯一点评、正文和媒体校验、作者与可编辑标记、完整更新、逻辑删除及门店评分/点评数重算。证据不保存Token、手机号、密码或媒体对象内容。

单体删除存在明确的非空更新缺陷：状态已变为`DELETED`但正文未被清空。微服务将按删除业务语义使用显式NULL修复，同时保留删除后不能重建和聚合重算规则。trade最近核销券最小查询的`baf3f3a`镜像已在VM私网部署，18项真实检查及首次部署恢复通过。identity已部署`94a1628`合并信任配置，merchant点评专用密钥仅含消费者会话/摘要范围；8项真实Nacos/OpenFeign检查覆盖真实消费者、最小摘要、管理员范围拒绝、注销即时失效、404和Gateway隔离。

platform点评媒体前置已实现：公开上传/删除保持`/v1/media/images`、字符串ID、单体返回字段、10MB与JPEG/PNG/WebP规则；消费者会话由独立Feign客户端和仅含`identity.consumer.verify`的服务身份向identity权威校验。内部准备、提交、回滚和状态查询只接受merchant的`platform.media.review`范围，新增媒体在准备时绑定到预分配点评ID，旧媒体只在merchant本地提交后删除，本地失败可把新增媒体恢复为临时状态。V3`media_review_binding_state`与既有命令去重共同保存恢复证据，首次并发准备只有一个操作获胜。

本地3项图片规则、33项platform常规测试和真实MySQL 16项运行测试通过；VM镜像`555d1ad`完成25项真实identity、Gateway、SeaweedFS、签名、幂等和数据库检查，原审计与经营媒体回归同时通过。旧镜像`1ab903d`在V3数据库上回退启动后，全部`media_asset`和点评恢复行逐行保持；旧版不暴露点评路由，恢复当前镜像后路由、实际OpenAPI、审计回执和23项查询对齐恢复。未降级数据库或删除卷。该platform前置标记“已实现”；公开媒体读取、后台清理调度及merchant点评接口仍未实现。证据见`docs/verification/platform-review-media.json`、`platform-deployment.json`和`platform-rollback.json`。

merchant已实现四条原公开点评路径。写入口实时调用identity消费者会话、trade最近核销券和platform媒体协议；merchant本地事务维护唯一点评、历史核销券快照、有序媒体ID关系、门店聚合和`ShopReviewChanged` Outbox。V4将`shop_review.content`改为可空，删除以条件SQL显式清除正文，保留终身唯一键和状态机。相同请求可从未确认Outbox读取原eventId和operationId，查询platform权威状态后补齐确认。本地14项clients、28项infrastructure（7项集成跳过）与103项merchant测试通过。

修复镜像`c93e98a`已定向部署，实际Gateway/OpenAPI、完整V1到V4迁移和24项业务场景通过。独立恢复探针另用真实非空图片验证公开创建、platform已准备而merchant未提交、merchant与Outbox已提交而platform未确认、platform停机503失败关闭、恢复后相同目标继续完成、旧媒体删除和最终点评删除；原eventId只产生一条本地确认回执。只有Gateway公开18080，merchant保持只读根文件系统，platform在故障注入后恢复健康。

消费认证点评子项及阶段9标记“已实现”。阶段20的`merchantReviewMediaRecovery`已按30秒周期有限扫描最新未确认变更；VM已验证停用门控、自动确认、platform中断失败关闭、恢复后同eventId续办、旧媒体清理和公开查询一致。门店治理实时刷新归阶段10，不改变阶段9公开业务结果的验收结论。证据见`docs/verification/merchant-review.json`、`docs/verification/merchant-review-recovery.json`与`docs/verification/merchant-review-media-xxl-job.json`。

### 2026-10-14 管理端入驻申请只读查询（已实现）

下一子项只迁移`GET /v1/admin/merchant-applications`和`GET /v1/admin/merchant-applications/{applicationId}`。隔离单体已完成10项基线，覆盖管理员域隔离、`MERCHANT_APPLICATION_REVIEW`权限、分页和时间范围校验、状态/城市/父类目/精确手机号筛选、列表手机号脱敏、敏感详情字段、查看审计、404与非法ID。历史一级类目在查询中保持原值，只在后续审核建店时映射到“其他”二级类目。

审批建店、驳回和私有媒体内容读取不属于列表/详情子项；私有媒体已由后续独立子项实现，审批与驳回已由后续独立子项完成VM与回滚恢复验收。微服务实现由merchant读取自有申请、账号和地域类目，identity同步校验管理员权限，platform提供媒体权威摘要并承接不可变审计；禁止跨库查询。基线见`docs/baseline/merchant-application-admin-query-samples.json`。

两条只读接口已实现：每次请求同步调用identity校验当前管理员与`MERCHANT_APPLICATION_REVIEW`，列表在merchant自有库完成相同筛选、排序、分页和手机号脱敏；详情读取platform权威媒体快照，历史审核人只通过identity最小摘要解析，并在返回敏感字段前同步提交platform查看审计。下游超时或拒绝均失败关闭，不使用投影做权限或敏感资源判断。merchant 44项、clients 8项测试通过；本地和VM Gateway均完成23项公开入驻与10项管理端基线，实际OpenAPI保留原operationId。提交`b131b2b`已定向部署；回滚`5d748f3`确认新路由不存在后恢复，业务行数、健康与端口隔离保持，恢复后全量场景再次通过。本子项标记已实现。

### 2026-10-14 管理端入驻申请私有媒体读取（已实现）

新增`GET /v1/admin/merchant-applications/{applicationId}/media/{mediaId}/content`。merchant每次请求先通过identity权威校验管理员会话和`MERCHANT_APPLICATION_REVIEW`，按顺序校验两个字符串正整数ID并确认自有申请存在，再通过签名OpenFeign调用platform；platform负责媒体绑定、用途和申请归属的最终判断。外部响应保持单体的权威MIME类型、长度、UTF-8内联文件名与`max-age=300, private`，下游对象存储或协议异常明确失败，不返回投影或占位字节。

隔离单体真实MySQL/Redis已把管理端基线从10项扩展为17项，新增未认证、无权限、两个非法ID、申请不存在、媒体绑定到其他申请和成功字节/响应头。merchant 47项、clients 8项测试通过；本地merchant连接VM MySQL、Redis、identity、platform及真实SeaweedFS，23项公开入驻与17项管理端基线逐项相等，实际OpenAPI保留`AdminMerchantApplicationController_content`、Bearer和`image/*`。

`d35763d`已定向部署VM，Gateway的17项管理端基线全部通过，成功场景实际读取已绑定SeaweedFS对象且字节长度与platform元数据一致。回滚至`b131b2b`的实际OpenAPI确认新路径不存在，恢复后实际OpenAPI、23项公开入驻和17项管理端场景再次通过；merchant表行数、V3迁移、只读根文件系统、健康和仅Gateway公开18080均保持。本子项标记已实现。

商户原有内部身份只包含`identity.admin.summary`，无法调用管理员会话校验；真实联调因此按预期返回403。现已将商户入驻审核专用身份升级为新的不可变keyId，并只合并`identity.admin.verify`与`identity.admin.summary`两个范围。旧密钥文件未覆盖，接收端信任通过新的只读环境文件原子切换。identity `21f56d9`已定向部署，真实注册与会话撤销回归通过；7项Nacos/OpenFeign检查覆盖停用历史摘要、审核会话范围、消费者跨范围拒绝及Gateway隔离。回滚到`8ec8fc5`后恢复`21f56d9`，账号数据和恢复后的双范围调用均通过，该配置子项标记已实现。


### 2026-10-14 identity 管理员受控摘要（已实现）

为管理端入驻申请详情补充 `GET /internal/v1/admins/{adminId}`。接口只接受服务身份和独立 `identity.admin.summary` 范围，不接受外部 Bearer；返回字符串 ID、显示名、当前角色和当前状态，不返回用户名、密码摘要、Token、会话或权限集合。历史申请即使由现已停用管理员审核，仍可显示审核人名称；不存在 ID 返回 404，非法 ID 返回 400。

`roamly-clients` 已增加固定路径、签名和最小 DTO 解码。identity 仍只读自身 `admin_user`，merchant 不获得 identity 数据库凭据，也不建立跨库 Join。真实 MySQL/Redis 集成中 identity 48 项、客户端 5 项均通过，实际 OpenAPI 为 27 项公开操作和 4 项内部操作；创建及无响应体管理员治理接口的成功状态文档同时按单体基线修正。identity `8ec8fc5` 已部署；`roamly-merchant` 最小范围经真实 Nacos/OpenFeign 完成停用历史账号、缺失账号、跨 scope 与 Gateway 双路径拒绝共 7 项检查。回滚到 `1057f34` 再恢复后同组检查再次通过；管理员会话 21 项、查询 35 项、写治理与审计回归通过。该内部能力标记已实现，并已由后续管理端入驻列表与详情投入生产调用。

### 2026-10-14 merchant 敏感申请查看审计接收（已实现）

platform 审计入口新增 `platform.audit.merchant` 范围，但只允许调用方 `roamly-merchant` 追加 `MERCHANT_APPLICATION_SENSITIVE_VIEWED` / `MERCHANT_APPLICATION`。identity 和验收调用方仍只能追加原身份域动作；商户调用身份域动作、身份调用商户动作、scope 交叉配置均失败关闭。原幂等、正文签名、nonce 防重放及本地事务语义不变。

内部 Feign 配置增加 identity、media、audit 三组独立凭据命名空间并保留旧配置回退。VM 凭据生成脚本为商户审计创建独立不可变密钥，只把公钥及单一 scope 合并到 platform 信任文件；既有媒体和 identity 密钥文件不覆盖。客户端 8 项及 platform 真实 MySQL/HTTP 13 项测试通过。platform `d9dfd7e` 已定向部署，6项真实签名/SQL检查覆盖允许动作、幂等回执、双向跨域拒绝、Gateway 隔离和单事实落库；回滚至上一已验收镜像再恢复后同组检查通过。该前置能力已实现，并已由后续商户管理端敏感详情生产调用。证据见 `docs/verification/merchant-audit-ingestion.json` 和 `platform-rollback.json`。

### 2026-10-14 merchant 入驻批准/驳回审计接收（已实现）

在既有 `platform.audit.merchant` 身份和同一内部审计接口上，白名单精确增加 `MERCHANT_APPLICATION_APPROVED` 与 `MERCHANT_APPLICATION_REJECTED`，对象类型仍只能是 `MERCHANT_APPLICATION`。没有放宽身份域动作、其他商户治理动作、对象类型或服务调用方；幂等回执、正文签名、nonce 防重放和本地事务保持不变。

本地 platform 真实 MySQL/HTTP 13 项测试零失败零跳过，允许三种申请动作并拒绝身份域反向写入和无关商户动作；常规 platform、clients 与 infrastructure 测试通过。`c51b3c8`已定向部署VM，7项真实签名与SQL检查确认三种动作分别只有一条事实和幂等回执，Gateway双路径继续拒绝内部接口。回滚到`102eccb`并恢复当前镜像后，509条既有审计记录、测试回执、实际OpenAPI、23项审计查询、服务健康和端口隔离保持，恢复后7项检查再次通过。本前置能力标记已实现，并已由后续 merchant 批准/驳回公开接口投入调用。

### 2026-10-15 merchant 点评专用调用边界（已实现）

merchant 已建立点评所需的三条独立 OpenFeign 通道：消费者会话与作者摘要、trade 最近核销资格、platform 点评媒体准备/提交/回滚/状态查询。三组通道使用独立配置前缀、密钥与精确路径白名单；消费者会话必须绑定外部 Bearer，作者摘要禁止传播 Bearer，trade 查询和媒体命令均拒绝外部认证、`TX_XID`及非预期幂等头。原入驻和头像媒体客户端不再包含点评命令，避免经营媒体凭据获得点评范围。

客户端真实 HTTP 测试共14项通过，其中新增消费者身份3项、trade与点评媒体3项，覆盖字符串长整型、签名正文、最小DTO、Bearer隔离、固定幂等规则、下游503不重试且不转换为成功；包含上游模块的编译链已通过。此子项没有新增公开路径、OpenAPI或Flyway，尚未生成VM merchant点评凭据，也未部署merchant；四条公开点评接口、本地事务和恢复Outbox仍为“开发中”。

### 2026-10-15 管理端入驻批准与驳回（已实现）

新增原单体两条POST审核接口。每次入口仍由identity同步校验`MERCHANT_APPLICATION_REVIEW`；批准在事务外读取platform权威媒体快照，再由merchant本地短事务锁申请、校验版本和完整资料、创建唯一来源门店并条件推进申请和游客账号。驳回规范化1至500字原因，并在同一本地事务推进申请和账号。根类目1/2继续映射106/208，门店初始状态、营业时间摘要、金额与计数初值保持单体。

数据库提交后注销申请账号全部merchant会话，并使用稳定派生键同步追加platform批准/驳回审计；精确重放会重复执行这些提交后动作以修复短暂故障，但不会重复建店或改变申请。platform或identity失败明确返回503，使用原外部幂等键可继续恢复。同键异版本/原因、不同键处理终态和相反决定的错误顺序保持单体。

隔离单体、本地真实跨服务与VM Gateway各执行18项场景并逐项相等，覆盖驳回后重新登录、恢复草稿、账号回到NOT_APPLIED及清空审核字段；merchant 55项、clients 8项与infrastructure 28项测试通过。`6c3cd21`按Git SHA定向部署，实际OpenAPI、数据库原子事实、两条platform审计、只读根文件系统、健康和仅Gateway 18080公开均通过。跨版本回滚到不含审核接口的`d35763d`再恢复后，业务计数和既有私有媒体路由保持，完整28/28/5/23/17/18项套件再次通过。本审核子项标记“已实现”，阶段9整体仍为“开发中”。

### 2026-10-15 platform消费者媒体公开读取（已实现）

单体上传点评图片后直接返回并公开读取`/media/user/review/{userId}/{year}/{month}/{uuid}.png`。微服务已补齐同一路径：Gateway只转发GET固定六段路径，platform按自有`media_asset.storage_path`权威查询并从私有SeaweedFS S3读取；临时和已绑定媒体可读，已删除及未知媒体返回404，对象存储不可用返回503。响应保持七天公开缓存，并增加`nosniff`。

该静态资源兼容路径不增加OpenAPI操作，不接受`/api`前缀、额外路径段或非GET方法。Gateway 3项、platform与上游37项测试通过。platform镜像`3c41528`完成既有审计、媒体、签名和存储回归；Gateway镜像`74cd64e`通过真实`18080`验证原字节、MIME、长度、七天公开缓存、`nosniff`、删除/未知404、路由拒绝和端口隔离。本子项标记“已实现”，阶段10仍因其他媒体、自动清理、审计全范围和实时连接保持开发中。边界见`docs/PLATFORM_PUBLIC_CONSUMER_MEDIA_ALIGNMENT.md`。

首次platform定向部署的新镜像已健康，但既有签名篡改探针只替换Base64URL末字符；当末字符只改变未使用填充位时，解码后的签名字节不变，探针误判为服务接受篡改并自动回滚。探针现改为解码签名、翻转实际字节后重新编码，确保每次都形成无效签名；该失败未修改业务结构或删除数据。

首次Gateway定向部署也在健康后由旧探针回滚：脚本仍将已上线merchant的`GET /api/v1/cities`期待为503，实际正确返回200。部署基线现同时要求该已迁移路由200，并用尚未迁移的product列表路由验证缺失上游503；未知路径404和内部路径隔离继续保留。

### 2026-10-15 管理端事件票据与SSE建连（已实现）

迁移单体`POST /v1/admin/event-tickets`与`GET /v1/admin/events`。platform使用Redis数据库2保存30秒一次性票据，值仅为管理员ID；连接端以`GETDEL`原子消费后，通过新的`GET /internal/v1/admins/{adminId}/authority`重新读取identity当前账号状态、角色和固定权限，再注册无服务端超时的SSE并发送`connected`帧。Bearer不写入票据，内部按ID授权也拒绝外部Authorization。

本地实现复用现有platform服务身份和`identity.admin.verify`范围，新增Redis依赖而不新增Flyway。重复、过期或损坏票据返回原业务403；停用账号返回401；Redis或identity不可用明确503。该票据子项只负责一次性票据、建连与25秒注释心跳；RocketMQ业务广播、注销/停用主动断开、管理员会话扇出、业务刷新跨实例分发和merchant WebSocket已由后续子项实现。identity与platform镜像`1e83907`已定向部署，13项真实Gateway/Nacos/Feign/Redis/SSE检查覆盖TTL、DB2隔离、原子复用拒绝、过期、停用后建连拒绝、实际OpenAPI、internal隔离和仅18080公开。本子项标记“已实现”；完整实时域仍因其他业务生产保持开发中。证据见`docs/verification/admin-sse.json`。

### 2026-10-15 merchant审核与门店治理实时生产（已实现）

商户申请批准/驳回和门店停用/恢复已在各自merchant本地事务中追加`MERCHANT_REVIEWED` Outbox；业务行与事件同成同败，精确幂等重放不新增事件。申请通知沿用申请ID为resourceId，批准携带字符串shopId、驳回携带null；门店治理沿用门店ID同时作为resourceId和shopId。投递器只领取`roamly-merchant + MERCHANT_REVIEWED`，使用独立ACL账号发布逻辑`roamly.realtime-event`，Broker失败保留原eventId和重试时间，不改变公开命令结果。

源码、21项定向测试、编译和最小权限配置已完成。merchant运行镜像对应`6888637`，验收脚本对应`89dec61`；VM以真实审核驳回、门店停用和恢复命令完成14项端到端检查。Broker与NameServer中断期间门店恢复仍提交成功，Outbox保留同一eventId并增加尝试次数；消息服务恢复后原事件被确认，platform Inbox仅一条且管理SSE收到恢复消息。专用账号仅能向`roamly-realtime-event`发布，跨Topic、消费和管理操作均被拒绝；所有容器恢复健康且仍只有Gateway 18080公开。本子项标记“已实现”，没有新增Flyway、OpenAPI或业务表变化。跨实例SSE、连接主动失效和merchant WebSocket已由后续子项补齐；其他业务生产者及XXL-JOB仍未实现，阶段10整体继续开发中。证据见`docs/verification/merchant-realtime.json`。

### 2026-10-15 管理员已连接SSE失效联动（已实现，本实例）

identity在管理员注销、本人改密、角色变化、停用和密码重置成功时追加`AdminSessionInvalidated`。有数据库业务事务的动作与`admin_user`修改共用本地事务，并在注销目标Token前完成事件追加；注销使用identity独立短事务，事件保存失败只记录脱敏故障类型，保持原注销成功语义。事件仅包含管理员字符串ID与固定原因，不包含Token、密码或权限快照，并复用现有identity Outbox、`roamly-domain-event`发布权限和platform Inbox。

platform审计消费者识别该identity事件，Inbox提交后关闭本实例该管理员的全部SSE；重复消息仍执行幂等断连，以覆盖Inbox提交后进程退出的窗口。公开接口、OpenAPI、Flyway和业务表均无变化。最终源码定向测试35项通过；此前完整回归为infrastructure 28项、clients 15项、identity 62项和platform 54项，通过后完成编译打包。

identity与platform已按`8a4e8ae`定向部署。VM的14项检查覆盖真实注销、仅修改显示名不断连、角色变化、账号停用、重复投递以及Broker与NameServer中断恢复：消息服务不可用时停用业务仍提交，原事件保持未确认并增加尝试次数；恢复后同一eventId确认，platform Inbox仍只有一条且原SSE连接关闭。四个参与容器恢复健康，仍仅Gateway公开18080。首次部署曾因新增存储组件存在两个构造器而健康失败，脚本自动恢复上一已验证镜像；`fb78f33`显式标注Spring构造器后复验通过，未修改数据卷。

本实例会话失效子项标记“已实现”。密码修改和密码重置由单元/事务测试覆盖，VM直接覆盖注销、角色变化和停用；HTTP审计兼容模式不发布会话事件。RocketMQ消费组本身仍是集群消费，跨实例断连由后续签名Redis扇出子项补齐。证据见`docs/verification/admin-session-invalidation.json`、`identity-deployment.json`、`platform-deployment.json`、`platform-realtime.json`和`admin-sse.json`。

### 2026-10-15 管理员会话跨实例Redis扇出（已实现）

保持RocketMQ审计消费组的集群消费与可靠重试，不切换为失败后不由Broker重投的广播消费。platform在Inbox已提交后向内部Redis频道发布仅含eventId、adminId、固定原因和HMAC的失效通知；每个运行实例验签后只关闭自己的SSE连接。独立HMAC密钥由部署脚本一次性生成并以0600文件挂载，不复用其他服务凭据。零订阅者或Redis发布失败会让原RocketMQ消息重试；Inbox重复消息仍重新发布，以覆盖Inbox提交后、Redis发布前崩溃的窗口。Redis通知不是业务事实，不替代RocketMQ、Outbox或Inbox。

源码、聚合编译、9项定向测试和platform相关全量57项测试已通过；infrastructure 28项中7项环境测试按设计跳过，clients 15项全通过。platform `03e1d03`已定向部署并通过既有完整回归；验收提交`1d86fde`启动同镜像临时副本完成14项VM检查。两个实例同时建立同一管理员SSE，伪造签名通知被两边拒绝，真实注销只保留一条Inbox记录并关闭两边连接；密钥文件保持0600，受限日志无Token或密钥，临时副本已删除，主实例健康且仅Gateway公开18080。本子项标记“已实现”。Redis整体停机未直接注入，因为identity同样依赖该Redis，零订阅者失败由单元测试覆盖；业务刷新事件的跨实例扇出已由后续子项补齐。证据见`docs/verification/platform-session-fanout.json`。

### 2026-10-15 业务刷新跨实例Redis扇出（已实现）

`roamly-platform-realtime`继续以集群模式消费并只写一条共享Inbox事实；提交后把原单体刷新结构经独立签名Redis频道扇出到所有存活platform实例。每个实例在内存中按eventId保留10分钟去重窗口，重复MQ消息可再次修复提交后发布窗口，但同一存活连接不会收到重复刷新。实例重启会丢失内存去重，同时原SSE连接也已终止，因此不会对旧连接重复投递。零订阅者或发布失败继续走原MQ有限重试与死信规则。

实现提交`8756c55`及验收脚本`ab3eacc`完成后，15项会话和刷新扇出定向测试、infrastructure 28项（7项环境测试按设计跳过）、clients 15项、platform 60项（17项环境测试按设计跳过）及聚合打包均通过。platform镜像`8756c55`定向部署并完成既有回归；清理修正`008031a`后的14项双实例VM检查覆盖两个订阅者、伪造签名拒绝、两边精确字段、FINANCE角色权限拒绝、共享Inbox单行、重复MQ消息双边去重、日志与端口隔离。临时副本已删除，主实例健康且仅Gateway公开18080。本子项标记“已实现”；Redis整体停机未直接注入，merchant WebSocket已由后续子项实现，其他业务域生产、后台恢复及调度仍未实现。共享HMAC不增加密钥文件或服务权限，公开事件结构、OpenAPI、Flyway和业务表无变化。证据见`docs/verification/platform-realtime-fanout.json`。

### 2026-10-15 merchant WebSocket（已实现）

迁移单体`GET /v1/merchant/ws`握手与`CONNECTED`、`PING/PONG`协议。连接由platform承载，握手时携带原商户Bearer，经现有签名Feign同步读取merchant权威会话；仅`ACTIVE`且已有门店的账号可建立连接。会话只保存在本实例并按shopId隔离，已验签的跨实例刷新提示同时投递管理SSE和对应门店WebSocket，不改变订单、核销或其他业务状态。Gateway只增加`GET + Upgrade:websocket + 精确路径`路由，`/api/v1/merchant/ws`兼容路径下游改写为原`/v1/merchant/ws`。Spring WebSocket 7.0.9依赖树、Gateway 4项、platform 65项（17项环境测试按设计跳过）、infrastructure 28项（7项跳过）、clients 15项及聚合打包通过。

实现提交`b0bd1f0`、验收工具`7b880d4`及两次探针修正`f5360dd`、`0585be9`完成后，platform与Gateway以`7b880d4`分别定向部署并通过既有回归。最终17项VM检查覆盖无Token连接关闭、`/api`与直接兼容路径、CONNECTED、PING/PONG、停用账号新握手拒绝、两个实例同店连接、异店隔离、精确大整数ID事件结构、共享Inbox单行和重复eventId双边去重；受限日志不含Token，临时副本已删除，两个正式容器健康且仍仅Gateway公开18080。本子项标记“已实现”，没有新增OpenAPI操作、Flyway或业务表。单体同样只在握手时校验账号，已建立连接不会因后续账号状态变化被主动关闭；业务命令仍必须重新执行权威权限检查。证据见`docs/verification/merchant-websocket.json`。

### 2026-10-15 platform媒体XXL-JOB清理（已实现）

对齐单体`business_media_asset`和`media_asset`两套清理语义：每轮各有限读取100条过期临时记录，以状态、归属空值和到期时间条件更新推进为已删除，再读取仍带清理标记的已删除记录；SeaweedFS S3删除始终发生在数据库短操作之外，成功后才清空重试标记，失败保留原标记并向调度中心返回失败统计。重复触发、并发触发和对象已不存在均应收敛到同一已删除状态，绑定记录不得被清理。

执行入口使用`platformMediaCleanup` Bean任务，不新增`@Scheduled`线程。XXL-JOB从已解析但未运行的3.2.0更新至官方当前3.4.2；在Boot 4.0.8依赖管理下实际解析Spring Context 7.0.9、Netty HTTP 4.2.17.Final、Gson 2.13.2和Groovy 5.0.8。platform V4为经营媒体新增`status,expires_at,id`全局清理索引，消费者媒体复用既有同序索引。3项清理定向测试、infrastructure 28项（7项环境测试按设计跳过）、clients 15项、platform 68项（17项环境测试按设计跳过）、依赖树和聚合打包均通过。无公开接口或OpenAPI变化。

VM已运行platform V4并注册内网执行器`http://platform:9999`。14项真实检查覆盖整点串行调度、经营与消费者过期媒体、实际S3对象删除、SeaweedFS中断时500失败与重试标记保留、恢复后补偿成功、重复触发空批次、调度持续启用、容器健康、凭据日志检查和仅Gateway 18080公开。该清理子项标记“已实现”；其他服务的过渡任务和完整观测仍属阶段20后续范围。证据见`docs/verification/platform-media-cleanup.json`、`platform-deployment.json`与`xxl-job-deployment.json`，部署边界见`docs/XXL_JOB_ALIGNMENT.md`。

### 2026-10-19 Prometheus指标基础（已实现）

gateway、identity、merchant、platform和trade加入由Spring Boot 4.0.8 BOM管理的Micrometer Prometheus Registry，实际解析版本为1.16.7。健康和指标端点统一迁到容器内`9090`管理端口；业务端继续监听`8080`，Gateway宿主机仍只映射`18080:8080`，因此外部`/actuator/**`应返回404。容器健康探针同步改读管理端口，不改变任何`/api/v1/**`业务路径、鉴权、状态机、金额口径或OpenAPI。

部署基线使用Prometheus 3.14.0固定镜像摘要、7天本地保留、只读根文件系统和独立持久卷，静态抓取当前五个运行服务。首批规则覆盖目标连续不可用和五分钟5xx比例超过5%；本子项只验证规则装载和告警状态，不包含通知发送。本地Gateway 4项、identity 70项、merchant 131项（排除工作区既有未提交断言）、platform 68项、trade 2项、clients 15项与infrastructure 28项通过，聚合打包、依赖树、Java健康探针和Python/YAML检查通过。VM已按`845eebc`部署五个服务并通过原业务回归；identity投递13项、platform媒体清理14项、merchant实时15项、点评恢复15项和入驻恢复14项在新镜像上重新完成故障验收。Prometheus验收提交`7352504`确认五个目标全部`UP`、JVM应用标签完整、两条规则运行时装载、外部Actuator均404、Prometheus无主机端口且只读根文件系统；本指标子项标记“已实现”。完整阶段20仍因通知、日志和追踪未完成而保持“开发中”。详细边界及证据见`docs/OBSERVABILITY.md`与`docs/verification/prometheus-deployment.json`。

### 2026-10-19 Grafana内网运行总览（已实现）

采用当前受支持主线Grafana OSS 13.2.2，新增固定Prometheus数据源和`Roamly Runtime Overview`文件预置仪表盘。八个面板覆盖健康目标、活动告警、抓取耗时、HTTP请求率、5xx比例、P95延迟、JVM堆占用和目标状态；查询只使用服务、应用和HTTP状态等受控标签，不引入用户、订单、Token或幂等键。

部署使用官方镜像不可变摘要`ac461fb3…`、非root用户472、只读根文件系统、独立`grafana-data`卷和Compose内网3000端口。匿名访问与注册关闭，管理密码只在VM以0600文件保存；后台插件更新关闭，使用镜像内置的固定Prometheus与Loki插件。VM API确认数据库健康、两个预置数据源、八个面板及八条指标查询，Grafana执行PromQL返回五个健康服务并通过统一查询接口返回Loki日志帧；强制重建后SQLite验证注释保留。回滚前一SHA和恢复当前SHA时健康与仪表盘均为200，最终无错误日志且只有Gateway公开18080。本子项标记“已实现”，证据见`docs/verification/grafana-deployment.json`；阶段20仍因外部告警通知和分布式追踪未完成而保持“开发中”。

### 2026-10-19 Alertmanager内网路由（已实现）

采用官方当前稳定Alertmanager 0.34.1，单实例关闭集群监听，使用120小时独立持久卷、非root用户、只读根文件系统和内网9093。Prometheus新增固定Alertmanager目标及自身指标抓取；路由按`alertname + job`分组，等待10秒、组间隔5分钟、重复间隔4小时。

当前接收器只建立路由终点，不包含邮件、聊天或外部Webhook配置，文档和证据保持`notificationIntegrationConfigured=false`。VM使用固定摘要部署后，`amtool`配置、Prometheus活动连接、六个抓取目标、合成告警活动状态、验证静默跨强制重建持久化和告警恢复均通过。回滚到上一Prometheus版本并停止Alertmanager时五个应用目标保持健康；恢复当前两组件并等待完整抓取周期后六目标和一个活动Alertmanager恢复。最终两组件日志无错误，Alertmanager非root、只读、无主机端口且只有Gateway公开18080。本路由子项标记“已实现”，证据见`docs/verification/alertmanager-deployment.json`和`docs/verification/prometheus-deployment.json`；阶段20因外部通知和分布式追踪未完成保持“开发中”。

### 2026-10-19 Loki与Alloy集中日志（已实现）

选用官方当前稳定Loki 3.7.8与Alloy 1.20.1。Loki采用单实例TSDB加文件系统存储和7天保留；Alloy使用官方`loki.source.docker`读取Compose日志，只保留`roamly-cloud`项目，排除Loki和Alloy自身以避免反馈循环。服务、容器和环境是固定低基数标签，Authorization、密码、Token、Secret和AccessKey类值在发送前替换。

首次发现只接纳最近1小时Docker日志，避免历史缓存超出7天保留或当前流乱序窗口；此后从`alloy-data`中的位置连续读取。该限制只影响集中日志启用前的旧容器输出，不改变应用日志或任何业务事实。

两组件仅加入Compose内网且不映射主机端口，配置只读，运行数据使用独立`loki-data`与`alloy-data`卷。Alloy以显式非root用户运行，并只读挂载Docker socket、动态加入socket组；该读取面仍能枚举本机容器元数据，因此只允许在受控测试VM运行。固定镜像摘要、镜像配置校验、真实日志、合成敏感值脱敏、Loki中断恢复、强制重建持久化、Grafana数据源查询和端口隔离均已通过。本子项标记“已实现”，证据见`docs/verification/loki-deployment.json`与`grafana-deployment.json`。不新增业务接口、OpenAPI、Flyway或业务规则；生产高可用与对象存储未实现。

### 2026-10-19 Tempo与OTLP接收基础（已实现）

选用官方当前稳定Tempo 3.1.0单体模式，本期测试VM使用独立文件系统卷；Alloy 1.20.1增加内网OTLP gRPC 4317与HTTP 4318接收、批处理和到Tempo的OTLP gRPC导出。两个OTLP端口均不映射主机，合成Trace只用于验证接收、存储和查询，不能代替五个Java服务的真实HTTP、Feign、消息或任务链路。

首次端到端运行已通过合成Trace写入查询和强制重建持久化，但稳定日志门禁发现Tempo 3.1.0会把空闲后端任务队列误记为错误，脚本据此停止Tempo且没有误报完成。官方修复尚未进入当前稳定镜像，现按官方配置项将`backend_scheduler.job_timeout`设为24小时长轮询，其他错误继续由严格门禁拦截。

提交`dae4361`最终通过固定镜像摘要、官方配置校验、合成Trace经Alloy写入查询、Tempo强制重建持久化、跨已验证Git SHA回滚恢复、恢复后稳定日志零错误和唯一Gateway 18080隔离。Gateway公开城市接口返回200、internal路径返回404；Grafana预置Tempo数据源并通过代理搜索返回该合成Trace，原Prometheus六目标和Loki查询保持正常。本接收基础标记“已实现”，证据见`docs/verification/tempo-deployment.json`与`grafana-deployment.json`。Java服务埋点、Trace上下文跨Gateway/Feign/RocketMQ/XXL-JOB传播、采样和敏感属性约束仍为“未实现”，阶段20继续“开发中”。

### 2026-10-19 Gateway到merchant HTTP链路（已实现）

Gateway与merchant开始接入Boot 4官方OpenTelemetry starter，测试VM通过内网OTLP HTTP向Alloy发送Trace，固定使用W3C传播和100%测试采样。资源属性仅包含服务名与测试环境；OTLP指标和日志导出关闭，继续使用现有Prometheus与Loki通道。公开接口、OpenAPI、Flyway、权限和业务逻辑均不改变。依赖树解析Micrometer Tracing 1.6.7和OpenTelemetry SDK 1.55.0；infrastructure 28项（7项环境跳过）、clients 15项、Gateway 4项、merchant 133项测试以及两模块聚合打包通过。待两服务部署、公开城市基线及同一Trace ID双服务Span通过后再标记“已实现”；其他三个运行服务及Feign、RocketMQ、XXL-JOB传播仍未实现。

首次以`0a38d0b`部署时，Gateway和merchant全部既有业务回归通过，但指定Trace ID未进入Tempo，脚本保持失败且没有生成证据。部署端点改用Boot 4原生`management.opentelemetry.tracing.export.otlp.endpoint`环境映射，并显式启用全局及OTLP Trace导出，待重新部署验证。

第二次以`4766736`部署时，Gateway通过，merchant在业务场景全部通过后由日志门禁发现OTLP exporter的OkHttp 5.2.1与RocketMQ传递的Okio 3.4.0不兼容，抛出`NoSuchMethodError`；部署脚本已自动回滚merchant到`0a38d0b`。父POM显式将Okio对齐到OkHttp要求的3.16.1；依赖树已确认所有相关模块选择3.16.1，infrastructure 28项（7项环境跳过，其中RocketMQ transport 6项全通过）、clients 15项、Gateway 4项、merchant 133项测试和聚合打包通过。远程链路仍须重新部署验收。

最终以`e278a40`重新部署Gateway和merchant，全部既有部署回归、健康检查和严格日志门禁通过。公开`GET /api/v1/cities`保持既有响应，调用方提供的W3C Trace ID在Tempo中保持不变，并同时包含`roamly-gateway`与`roamly-merchant`共4个Span；业务响应正文未进入Trace，受限属性检查、Prometheus六目标、四组件运行错误和唯一18080主机端口均通过。本HTTP链路子项标记“已实现”，证据见`docs/verification/http-tracing.json`；identity、platform、trade及Feign、RocketMQ、XXL-JOB上下文传播仍未实现。

### 2026-10-19 Gateway到platform再到identity的Feign链路（已实现）

identity与platform接入同一Boot OpenTelemetry starter和OTLP/W3C运行约束；`roamly-clients`增加由Cloud BOM管理的Feign Micrometer 13.6.1适配器，使存在ObservationRegistry的调用方自动创建客户端Span并传播上下文，不改变内部签名、服务身份、超时、DTO或错误语义。依赖树确认OpenTelemetry 1.55.0、Okio 3.16.1与Feign Micrometer 13.6.1；infrastructure 29项（7项环境跳过）、clients 15项、identity 70项（23项环境跳过）、platform 68项（17项环境跳过）及聚合打包通过。VM使用公开管理员审计查询验证Gateway→platform HTTP与platform→identity OpenFeign父子边，并继续检查业务响应、敏感属性、运行错误和端口隔离。

首次部署中identity自身注册、会话撤销和错误码回归通过，但platform回归等待identity审计Outbox清空时超时并自动恢复上一已验证镜像。Broker、NameServer和网络均健康，identity保留原eventId重试且未丢业务事实；受限日志确认直接原因为`MQClientException`，仍不足以区分客户端响应码和更深层类型。重试日志继续补充根原因类与RocketMQ响应码，不记录异常消息、事件载荷或凭据，待定向重部署诊断后再判断是否为追踪依赖兼容问题。

受限诊断确认RocketMQ响应码14由VM磁盘93%触发Broker写保护，并非追踪依赖冲突。仅清理Docker构建缓存与非活动发布中的可重建JAR副本，保留全部镜像、Compose、当前/最近发布和数据卷；磁盘降至75%后5条原事件自动恢复为`CONFIRMED`。重试platform时，Feign观测层在签名拦截器之后生成客户端Span并替换父Span ID，导致接收方按新`traceparent`校验旧签名而拒绝。服务证明现固定签名Trace ID和采样标志，允许观测层在同一Trace内重建父Span ID；trace ID、采样标志、身份、路径、Token、事务、幂等键和正文仍受签名保护，并已通过本地及VM回归。

Java服务证明与Python部署探针统一使用相同Trace规范化，避免真实服务已接受新证明而审计、媒体和trade部署探针仍按旧的完整`traceparent`签名产生误报。该变更只更新测试签名字节，不改变探针发出的Header、业务请求或预期响应。

首次协调部署还发现merchant和trade的外层应用JAR仍嵌入旧版共享基础包；相同Git SHA的镜像因此形成混合协议并在媒体、点评资格调用处明确返回503。完成依赖模块测试后执行干净打包，逐一更新trade、merchant、platform并重跑原业务回归；identity注册/会话、trade资格、merchant全域和platform审计/媒体均通过，未改业务结果、数据库或公开协议。

最终以`d0215f8`完成真实公开管理员审计查询。调用方指定的W3C Trace ID在Tempo中保持一致，`roamly-gateway`、`roamly-platform`和`roamly-identity`共10个Span形成Gateway→platform及platform→identity父子边；原分页响应保持一致，Trace不含受限属性、测试用户名、Token或测试展示名。Prometheus六目标为`UP`、相关组件近两分钟运行错误为零且仍只有Gateway公开18080。本OpenFeign链路子项标记“已实现”，证据见`docs/verification/feign-tracing.json`；RocketMQ、XXL-JOB、trade追踪及生产采样策略仍未实现。

部署脚本现对Gateway、identity、platform、merchant与trade执行胖JAR嵌入依赖内容校验。校验忽略ZIP时间戳和Manifest构建元数据，逐项比较当前`roamly-api`、`roamly-infrastructure`及需要时的`roamly-clients`内容；缺失或旧依赖在上传镜像前立即失败并要求干净聚合打包，防止镜像标签与实际字节码不一致。Python语法、合成一致/过期拒绝断言及当前四个已更新服务产物检查通过；Gateway旧本地产物被正确识别为需重打包，未触发远程部署。

### 2026-10-19 identity到platform的RocketMQ消息链路（已实现）

identity审计Outbox发布器在事务外创建RocketMQ PRODUCER Span，并把当前W3C上下文写入消息用户属性；platform审计消费者从消息属性提取父上下文并创建CONSUMER Span。事件信封、eventId、Broker确认、重试、死信、Inbox去重和审计事实均保持原语义，Trace不参与业务判断，也不写入事件载荷或业务表。

本地相关模块70余项测试和编译已通过，新增W3C注入/提取测试证明Trace字段不占用业务信封。VM验收将要求真实管理员登录同时完成Outbox确认、platform Inbox与审计事实，并在Tempo中形成roamly-identity生产Span到roamly-platform消费Span的父子边。由于Outbox异步派发时没有持久化原HTTP Span上下文，生产Span会从派发线程开启新Trace；本子项不宣称HTTP请求跨持久化Outbox连续。merchant及其他业务消息、XXL-JOB传播仍未实现。

首次VM验收暴露消息消费者身份偏差：消费者把identity事件以内部分组名roamly-identity-audit提交给审计服务，而审计写入白名单要求权威生产服务roamly-identity，导致Outbox虽已Broker确认但platform以AUDIT_ACTION_DENIED重试。现改为直接复用已校验的事件生产者常量，并让单元测试实际执行Inbox回调后断言调用方身份；修复提交、VM重新部署及故障窗口消息重放恢复均已完成。



最终以9a246c9完成RocketMQ消息链路验收。首次验收暴露并修复消费者使用分组名代替权威事件生产者的问题；故障窗口8条有效审计事件使用现有最小权限工具按原eventId重放，全部收敛为一条Inbox和一条审计事实。随后真实管理员登录在Tempo形成identity发布到platform消费的父子边，敏感与高基数字段为空，Prometheus目标、运行日志和唯一18080端口门禁通过；强制重复投递仍只保留一条Inbox和事实。证据见docs/verification/rocketmq-tracing.json、platform-rocketmq.json和platform-audit-recovery.json。HTTP跨持久化Outbox连续、其他业务消息与XXL-JOB传播仍未实现。

### 2026-10-19 XXL-JOB任务Trace（已实现）

identity审计投递、platform媒体清理以及merchant实时投递、点评媒体恢复、入驻提交恢复五个处理器已统一接入OpenTelemetry根Span。调度协议没有传入W3C上下文，因此明确从新Trace开始；仅记录固定调度系统和处理器名，业务失败结果与异常标记错误，不写任务日志ID、业务ID、事件ID、批次统计或凭据。该改动不改变公开接口、业务任务、XXL-JOB调度定义、重试规则、Flyway或业务事实。本地基础设施32项（7项环境跳过）、clients 15项、identity 70项（23项环境跳过）、merchant 133项和platform 68项（17项环境跳过）均通过。

VM已运行`286c8b1`的identity、platform与merchant并通过原业务回归。Tempo返回五个任务的成功独立根Span；SeaweedFS中断时platform媒体任务为错误状态，恢复后成功，测试对象与数据库夹具已清理。Trace受限属性为空，Prometheus六目标为`UP`，相关组件运行错误为零且仍只有Gateway公开18080。本子项标记“已实现”，证据见`docs/verification/xxl-job-tracing.json`；阶段20仍因其他业务消息、尚未迁移服务追踪和外部通知保持“开发中”。

### 2026-10-19 merchant到trade内部HTTP链路（已实现）

trade新增Boot 4官方OpenTelemetry starter，部署配置沿用内网Alloy OTLP HTTP、W3C和测试100%采样，不改消费资格业务、签名、接口、OpenAPI、Flyway或数据归属。真实消费者点评的无核销资格请求仍返回403且未写点评事实，同一Trace包含Gateway→merchant、merchant→identity及merchant→trade父子边；手机号、昵称、Token、正文和受限属性键未进入Trace。框架标准URL属性可能包含路径业务ID，本实现不追加自定义业务ID属性。依赖树确认Boot 4.0.8、Micrometer Tracing 1.6.7和OpenTelemetry 1.55.0，基础设施32项（7项环境跳过）及trade 2项测试、干净聚合打包和内嵌模块完整性通过。VM运行`6297da3`的trade镜像，原消费资格18项回归、六个监控目标、相关日志和唯一18080端口均通过；证据见`docs/verification/trade-tracing.json`与`docs/verification/trade-consumption-eligibility.json`。本子项标记“已实现”，阶段20仍因其他业务消息与外部通知保持“开发中”。

### 2026-10-19 merchant实时RocketMQ链路（已实现）

merchant实时Outbox发布器复用基础组件的RocketMQ生产Span与W3C消息属性，platform实时消费者从消息属性恢复父上下文并创建消费Span。既有事件信封、Topic、ACL、Outbox确认、Inbox去重、Redis跨实例扇出、SSE结构、重试和死信规则不变。基础设施32项（7项环境跳过）、clients 15项、merchant 133项和platform 68项（17项环境跳过）通过，干净聚合打包与两个应用JAR的内嵌模块完整性通过。VM运行`5b87acb`的merchant和platform，真实申请驳回保持`REJECTED`版本2，Outbox一次确认且Inbox恰好一条；Tempo形成任务根Span、发布Span和消费Span共5个，并存在merchant→platform父子边。受限属性、夹具和凭据为空，六个监控目标、相关日志和唯一18080端口通过，测试商户业务行已清理，认证审计夹具按既有不可变事实规则保留；证据见`docs/verification/merchant-rocketmq-tracing.json`。本子项标记“已实现”，HTTP到Outbox连续Trace仍明确为未实现。

## 2026-10-19 content分区目录与关注（已实现）

首个content切片覆盖公开分区列表、公开分区详情及当前消费者幂等关注/取消关注。content只写`content_section`和`section_follow`，消费者会话始终通过identity受控内部接口实时校验；匿名请求不调用identity，携带Bearer时必须有效，`followedOnly=true`必须登录。关注命令先做无事务存在性预检，再在事务外校验identity，最后于content本地短事务重新校验分区并写关系，远程调用不占用数据库事务。V3以前向迁移写入单体既有5条稳定官方分区，字符串ID、`sort,id`顺序、停用分区404及204幂等结果保持单体语义。本地infrastructure 32项（7项环境跳过）、clients 15项和content 7项测试及干净聚合打包通过。VM运行`8871033`镜像，独立MySQL完成V1至V3，Gateway/Nacos、实际OpenAPI、真实会话、并发关注、identity故障关闭、停用分区隐藏、回退`700d5fc`再恢复当前镜像、只读根文件系统和唯一18080端口均通过。证据见`docs/verification/content-sections.json`。分区动态、帖子、评论、点赞和用户关注不在本子项，content全域继续“开发中”。

content指标已加入Prometheus固定抓取配置和按应用标签校验。部署门禁按共享构建入口与各服务自身目录核对已部署SHA，避免其他服务目录新增导致误报，同时仍拒绝真正过期的服务镜像。Prometheus以`e8c0c79`定向更新后，六个应用目标和Alertmanager共七个目标全部`UP`，content JVM标签、规则、公开Actuator 404、容器隔离和唯一18080端口均通过；证据见`docs/verification/prometheus-deployment.json`。

content链路验收使用已登录消费者的空关注分区查询，不写content业务事实。最新`6865a59`镜像复验原`200/OK`空列表、Gateway→content与content→identity父子边、三个服务10个Span、敏感属性空集、七个监控目标、五个相关组件错误为零和唯一18080端口；测试账号已清理。本链路标记“已实现”，证据见`docs/verification/content-tracing.json`。

## 2026-10-19 content用户关注（已实现）

用户关注切片已完成关注、取消关注、状态查询和共同关注4个公开接口。content只写自身`follow`表，当前用户继续由identity会话权威确认；共同关注在content数据库求交后，通过不携带外部Bearer的受控摘要接口读取`id/nickName/icon`。远程身份调用不进入本地事务，唯一索引吸收并发重复关注，重复取消保持204。单体没有额外校验目标用户或禁止自关注，本切片不新增这些业务规则。身份凭据升级为新v2键并最小增加`identity.consumer.summary`权限，同时保留旧v1信任用于已验证镜像回退。

VM以`6865a59`完成三个并发关注只形成一条关系、共同关注三字段摘要、单体兼容的自关注与未预校验目标、重复取消、匿名401、无效ID 400、identity停机503、8项实际OpenAPI、夹具清理及旧镜像回退恢复。新镜像Trace、七个监控目标、相关日志和唯一18080端口复验通过；证据见`docs/verification/content-sections.json`、`content-tracing.json`与`docs/openapi/content-deployed.json`。本子项标记“已实现”。

首次VM部署在实际OpenAPI检查处停止并自动恢复`8871033`，identity和content均健康、公开分区仍返回5项。新增泛型响应改变了Springdoc扫描顺序，文档未自动注册`SectionVO`组件；配置已显式注册全部公开DTO Schema，避免文档完整性依赖控制器扫描顺序，仍需重新部署验收。

首次VM执行确认公开接口返回200空列表，随后因验收脚本误用`SUCCESS`而非统一响应码`OK`主动停止，测试账号已清理且没有content事实写入；修正后仍需完整复验。

## 2026-10-19 content动态点赞（已实现）

新增`PUT/DELETE /v1/posts/{postId}/like`和`GET /v1/posts/{postId}/likes`，保持单体的204命令结果、公开分页查询、页码边界、字符串用户ID、点赞时间与关系ID升序及已注销用户占位。content独占写入`post`和`post_like`；当前消费者会话和点赞用户三字段摘要由identity权威提供，外部Bearer不传播给摘要调用。远程身份调用位于content本地事务外，`post_like`唯一键吸收并发重复请求，关系和`liked_count`在同一本地短事务提交，状态并发变化返回`POST_STATUS_CONFLICT`且回滚关系。本地新增7项测试；VM以`d9dd1a4`完成11项实际OpenAPI、三个并发点赞唯一关系与单次计数、重复取消、匿名升序分页、已注销用户占位、400/401/404、identity停机503与恢复、夹具清理、上一`6865a59`镜像回退再恢复、只读根文件系统和唯一18080端口验收。恢复后跨三服务Trace与七个Prometheus目标通过，相关组件无运行错误。无Flyway或依赖变化，证据见`docs/verification/content-sections.json`、`content-tracing.json`和[content对齐记录](docs/CONTENT_ALIGNMENT.md)。

## 2026-10-19 content评论点赞（已实现）

新增`PUT/DELETE /v1/comments/{commentId}/like`，保持单体204幂等结果、隐藏评论404、已删除评论409和计数失败500。identity会话在事务外权威校验；content随后在本地事务内锁定评论，依靠`post_comment_like`唯一键维护关系，并原子更新`post_comment.liked_count`。不额外校验帖子状态，保持单体已有处理顺序。新增6项控制器与服务测试；VM以`97ef766`验证三个并发点赞唯一关系与单次计数、重复取消归零、400/404/409、identity停机503与恢复、13项实际OpenAPI、全部夹具清理、上一`d9dd1a4`镜像回退再恢复、只读根和唯一18080端口。恢复后跨三服务Trace、七个监控目标与运行日志复验通过。本子项标记“已实现”。

## 2026-10-19 content评论主流程（已实现）

新增根评论创建/列表、回复创建/列表和作者删除5个公开接口，保持单体的201/204结果、字符串ID、HOT/LATEST游标、同排序值偏移、前两条回复预览、删除根评论占位和公开接口可选认证。identity会话与三字段摘要均在content本地事务之外调用；创建和删除在本地短事务内锁定权威行，并原子维护动态评论数、根回复数与作者参与标识。请求体空白或超过1000字符、分页越界和非法ID返回稳定400；作者越权403，缺失或隐藏404，状态冲突409。新增12项控制器与服务测试后content共38项通过，基础设施32项（7项环境跳过）和clients 15项回归通过；无依赖和Flyway变化。

首次VM验收在删除动态作者回复时严格失败并自动回滚到`97ef766`。真实MySQL 8.4复现确认单体原`UPDATE`语句从正在更新的`post_comment`再次子查询会触发1093；实现改为在同一本地事务和已持有根评论写锁的前提下先统计有效作者回复，再条件更新`author_replied`。业务判断、锁范围、回滚语义和公开错误保持不变，后续完整复验通过。

最终以`3061e7f`定向部署content并完成49项真实检查：18个实际OpenAPI操作、Knife4j、V1/V2/V3、Gateway/Nacos、根评论和嵌套回复、HOT/LATEST与升序游标、两条预览、作者权限、删除占位、计数与作者参与、400/401/403/404/409、identity中断无写入、夹具清理、上一`97ef766`镜像回滚和当前恢复全部通过。恢复后Gateway→content→identity共10个Span，七个Prometheus目标全部UP，相关运行错误为零且仍只有Gateway发布18080。本子项标记“已实现”；阶段11仍因动态发布、详情、列表、媒体与Feed未实现而保持“开发中”。

## 2026-10-19 content动态删除（已实现）

迁移`DELETE /v1/posts/{postId}`，保持单体先校验消费者身份、再在content短事务内锁定正常动态、校验作者并条件更新为`status=2`的规则。删除不清理`post_media`、`post_like`、`post_comment`或冗余计数；缺失、隐藏、已删除与重复删除返回`POST_NOT_FOUND`，非作者返回`FORBIDDEN`，并发状态变化返回`POST_STATUS_CONFLICT`。无Flyway、依赖或跨库写入变化。

本地content 44项、infrastructure 32项（7项环境跳过）、clients 15项及五模块干净打包通过。VM最终运行`3d5ed03`并完成55项检查：19个实际OpenAPI操作、Knife4j、V1/V2/V3、真实作者与非作者权限、`status=2`、历史关系和计数保留、重复删除、identity停机无写入、夹具清理、上一`3061e7f`镜像回滚和当前恢复均通过。恢复后Gateway→content→identity为10个Span，七个Prometheus目标UP、五个相关组件运行错误为零，仅Gateway发布18080。本子项标记“已实现”；动态发布、更新、详情、列表、媒体和Feed仍未实现。

## 2026-10-19 content动态详情（已实现）

迁移公开`GET /v1/posts/{postId}`，保持单体只展示`status=0`动态、匿名可读且携带的消费者会话必须有效。content从自身`post`、`post_media`、`post_like`、`follow`和`content_section`组装事实与当前用户标记；identity提供作者摘要，platform按有序媒体ID返回最小媒体摘要，merchant返回历史门店摘要。外部Bearer只用于identity会话校验，不传给摘要接口；三类远程读取均不进入content数据库事务。作者已删除时显示单体占位，媒体缺失时跳过，门店缺失时返回空摘要，停用分区和关闭门店仍按历史记录展示。

本地infrastructure 32项（7项环境跳过）、clients 19项、content 49项及五模块干净打包通过。VM最终运行`810653b`并完成66项检查：20个实际OpenAPI操作、真实四库摘要、当前用户标记、400/401/404/503、三类下游中断恢复、只读事实与夹具清理、上一`3d5ed03`镜像回退和当前恢复全部通过。恢复后一次真实详情请求形成Gateway→content及content→identity/platform/merchant的五服务11个Span，未捕获敏感属性；仅Gateway发布18080。本子项标记“已实现”，证据见`content-sections.json`、`content-post-detail-tracing.json`和`content-deployed.json`。阶段11仍因动态发布、更新、列表与Feed未实现而保持“开发中”。


## 2026-10-20 content动态更新（已实现）

`PUT /v1/posts/{postId}`已完成本地实现。公开DTO保持完整替换标题、正文、媒体顺序、探店标记、分区、门店和可选坐标/位置标签；作者、正常状态、默认分区、探店分区、活动门店、城市区县与媒体归属规则均沿用单体。identity新增仅返回当前城市的最小资料，merchant新增只读位置解析，platform V5新增`media_post_binding_state`并提供准备、提交、回滚和状态查询；content在远程准备后以本地短事务更新`post`、`post_media`和`PostChanged` Outbox，提交后再确认platform媒体。外部Bearer仅传给identity会话校验，其他内部调用使用独立服务身份。

本地干净测试已通过：infrastructure 32项（7项环境跳过）、clients 22项、identity 71项（23项环境跳过）、merchant 139项、platform 71项（18项环境跳过）、content 51项。VM上identity、merchant、platform和content均已定向部署；platform V5及动态媒体协议完成11项专项检查，content最终镜像`cda9180`完成76项整体检查，其中动态更新10项覆盖鉴权、校验、普通与探店完整替换、权威位置、媒体顺序、提交窗口同请求恢复、旧媒体删除、platform故障无本地写入及四库夹具清理。实际OpenAPI共21个公开操作，`PostUpdateDTO`长度、唯一媒体与错误响应一致；上一`c586b52`镜像回退和当前恢复、dev02重启后健康、只读容器及仅Gateway公开18080均通过。本子项标记“已实现”；自动后台媒体恢复和动态更新专项Trace仍归阶段20，不扩张本接口业务结果。

## 2026-10-21 content动态发布（已实现）

`POST /v1/posts`保持消费者认证、201字符串ID和无公开幂等键契约。content使用MyBatis-Plus默认全局Long生成器在远程准备前分配动态ID；identity提供当前城市，merchant解析普通或探店权威位置，platform准备并确认临时POST媒体；content本地短事务原子写`post`、有序`post_media`和`PostChanged(action=CREATED)` Outbox。位置或媒体准备失败不写动态，本地事务失败回滚platform准备；关注流由已提交创建事件承载，不影响发布成功结果。

本地聚合测试共109项通过，其中infrastructure 32项（7项环境跳过）、clients 22项、content 55项；另有PostController专项5项通过。VM最终镜像`8511388`完成84项整体检查，其中发布8项覆盖鉴权校验、普通与探店事实、全局Long ID、创建Outbox、确认回执、重复与越权媒体、有序媒体、platform故障无脏写和四库清理。实际OpenAPI共22项操作，上一`31eb7f6`镜像回滚和当前恢复、只读根及唯一18080端口均通过。本子项标记“已实现”；无人值守媒体确认恢复和发布专项Trace仍归阶段20。

## 2026-10-21 content分区动态列表（已实现）

已实现公开`GET /v1/sections/{sectionId}/posts`的LATEST/HOT游标、城市隔离、可选消费者会话、媒体批量摘要、点赞/关注状态和热门评论卡片。content只读自有业务表；作者摘要、媒体摘要和城市有效性分别由identity、platform和merchant权威接口提供，远程读取不进入数据库事务。首次VM验证发现未知城市被通用发帖位置接口按其原规则回退为默认城市，导致列表筛选错误返回503；部署脚本已自动恢复上一content镜像。

merchant新增`GET /internal/v1/cities/{cityCode}/content-availability`最小只读权威查询，未知或停用城市明确返回`404/CITY_NOT_FOUND`。content改用独立`merchant.city.content-read`范围；服务身份升级为v3并保留v1/v2受信公钥供旧镜像回滚。修复后本地infrastructure 32项（7项环境跳过）、clients 23项、merchant 141项和content 60项全部通过，无依赖和Flyway变化。

VM最终运行`bb48e9b`的merchant和content镜像。merchant城市接口完成启用/缺失城市、专用范围、跨范围拒绝、Gateway隔离、实际OpenAPI和完整既有领域回归；content完成94项整体检查，其中11项列表专项覆盖LATEST/HOT、同值offset、Unicode预览、有序媒体、热门评论、三类关注标记、可选认证、400/404、三类下游中断恢复和四库清理。实际OpenAPI为23项操作；content上一`8511388`镜像以及merchant上一`3cf503f`镜像均完成回退和恢复，业务行数与唯一18080端口保持不变。证据见`docs/verification/content-section-posts.json`、`content-sections.json`、`merchant-shop-content.json`和`merchant-rollback.json`。本子项标记“已实现”；用户/门店动态列表和推荐/关注Feed仍未实现，阶段11继续“开发中”。

## 2026-10-21 content用户动态列表（已实现）

新增公开可选认证`GET /v1/users/{userId}/posts`和需消费者会话的`GET /v1/users/me/posts`。目标用户存在性与当前会话由identity权威确认，content只按`user_id/status/create_time/id`读取自身动态，按页码返回正常状态卡片；作者、跨分区、媒体、点赞、关注、分区关注和热门评论继续复用既有最小摘要组装。查询不写业务事实，不把远程调用放入本地事务，也不引入新的数据库、缓存或消息语义。

卡片上下文已从单分区改为按本页分区ID批量组装，使用户跨分区动态保留各自历史分区和关注标记，原分区列表结果不变。本地infrastructure 32项（7项环境跳过）、clients 23项和content 63项通过。

VM最终运行`27b2d7a`并完成104项整体检查，其中用户列表专项10项覆盖公开/当前用户页、正常状态过滤、稳定分页、跨分区与有序媒体、三类关注标记、400/401/404、identity/platform中断恢复和三库夹具清理。实际OpenAPI为25项；回退`bb48e9b`确认两条路由均不存在，恢复后路由、镜像、健康、只读根和唯一18080端口通过。证据见`docs/verification/content-user-posts.json`、`content-sections.json`和`docs/openapi/content-deployed.json`。本子项标记“已实现”。

## 2026-10-21 content门店动态列表（已实现）

新增公开可选认证`GET /v1/shops/{shopId}/posts`，保持单体的活动门店前置校验、探店和正常状态过滤、`create_time,id`倒序、时间游标及同值offset语义。merchant新增`GET /internal/v1/shops/{shopId}/content-availability`，在既有`merchant.shop.content-read`服务范围内只返回活动门店ID；历史动态详情继续使用不按状态过滤的`content-summary`，停用门店的历史展示不受影响。content仅查询自身`post`事实并复用现有卡片组装，不复制门店状态，不传递外部Bearer。

本地infrastructure 32项（7项环境跳过）、clients 24项、merchant 143项和content 66项通过。未新增依赖、DDL、Flyway、跨库SQL或消息语义。

merchant镜像`0593884`完成完整既有领域回归及11项内容权威专项，活动状态、停用历史摘要、专用范围、签名、内部路径隔离和夹具清理均通过。content最终镜像`711b045`完成114项整体检查，其中门店列表专项10项覆盖活动门店、探店与正常状态过滤、同时间游标、卡片标记、400/401/404、merchant/identity/platform中断恢复和四库清理；实际OpenAPI为26项。回退`27b2d7a`确认门店路由不存在，恢复后镜像、健康、只读根和唯一18080端口通过。证据见`docs/verification/content-shop-posts.json`、`merchant-shop-content.json`、`content-sections.json`和两份实际OpenAPI。本子项标记“已实现”。

## 2026-10-21 content推荐与关注Feed（已实现）

新增公开可选认证`GET /v1/feeds/recommended`和需消费者会话的`GET /v1/feeds/following`。推荐流以merchant启用城市为候选集硬边界，提交完整坐标时复用merchant位置解析取得权威城市和区县；区县只按单体公式对热度分值做120/100整数软加权，不过滤同城其他区县。关注流直接按content自有`follow`关系筛选正常动态，不依赖Redis投递结果。两条流都保持`size+1`探测、可复算游标、同值offset及首次请求不能带非零offset的规则，并复用现有完整卡片组装。

本地infrastructure 32项（7项环境跳过）、clients 24项和content 73项测试通过；无DDL、Flyway、依赖、跨库SQL或消息变化。VM最终镜像`561421f`完成124项整体检查，其中Feed专项10项覆盖城市硬过滤、正常状态过滤、热度与时间游标、区县软加权、部分坐标兼容、完整登录卡片、400/401/404、merchant/identity/platform故障恢复和三库夹具清理；实际OpenAPI为28项。上一`711b045`镜像回退确认两条Feed路由不存在，当前镜像恢复后健康、只读根且仅Gateway发布18080。两条接口及阶段11标记“已实现”，证据见`docs/verification/content-feeds.json`、`content-sections.json`和实际OpenAPI。

## 2026-10-22 product公开商品查询（开发中）

首个切片已实现公开门店商品列表、商品详情及merchant门店权威快照。首次VM部署发现`VoucherProductServiceImpl`生产构造器未显式标注；第二次确认脚本复用了旧可执行JAR；第三次确认2099年夹具超出MySQL `TIMESTAMP` 上限。三次失败均自动恢复上一merchant并停止product，未变更数据卷；对应修复分别增加真实Spring装配测试、部署前强制聚合打包及执行时间后七天的待售夹具。

最终提交`e4e6459`已部署并完成13组检查：四类券型、销售资格、字符串ID、错误码、V1/V2十二张表、双向数据库账号隔离、实际OpenAPI/Knife4j、Gateway内部路径隔离、merchant停机失败关闭与恢复、夹具清理、首次版本回滚和当前恢复均通过。product与merchant为只读根文件系统，仍仅Gateway发布18080。首个公开查询切片标记“已实现”；商品媒体已在后续子项实现，商户管理、管理员审核、补贴、库存命令、销量事件和交易可购快照未实现，阶段12继续“开发中”。证据见`docs/verification/product-public.json`、`product-deployment.json`和实际OpenAPI。

## 2026-10-22 product商品媒体内容（已实现）

已本地实现公开`GET /v1/voucher-products/{productId}/media/{mediaId}/content`。product只判断自有商品是否`APPROVED`，不追加在售、库存或门店活动限制；platform只判断经营媒体为`BOUND`、归属指定`VOUCHER_PRODUCT`且用途为`VOUCHER_COVER`或`VOUCHER_DETAIL`，再从私有S3对象存储读取字节。内部调用使用独立`platform.media.product-read`范围、签名GET和无重试客户端，不传播外部Bearer、`TX_XID`或幂等头。

本地infrastructure 32项（7项环境跳过）、clients 27项、platform 73项（18项环境跳过）和product 16项通过；无DDL、Flyway或业务表变化。VM提交`33c1a87`完成12组检查：实际SeaweedFS字节及公开响应头、审核/归属/用途隐藏、独立签名范围、跨范围拒绝、Gateway内部路径隔离、双服务OpenAPI、platform与SeaweedFS故障恢复、夹具清理、上一版本回滚及当前恢复均通过。首次故障注入发现product 5秒读取超时早于platform S3 10秒总超时，已将专用客户端调整为12秒并复验`OBJECT_STORAGE_UNAVAILABLE`透传。product和platform均保持只读根、无主机端口，仍仅Gateway发布18080。媒体子项标记“已实现”，阶段12因商户管理、审核、补贴、库存、销量及交易内部能力未迁移而继续“开发中”。证据见`docs/verification/product-media.json`和两服务实际OpenAPI。

## 2026-10-22 product商户商品只读管理（已实现）

已实现`GET /v1/merchant/voucher-products`和`GET /v1/merchant/voucher-products/{productId}`。product以独立`merchant.session.verify`服务身份转发外部商户会话，merchant实时返回账号状态、角色和门店范围；product只允许ACTIVE的TENANT/MANAGER访问，并按`shopId`读取自有七张商品事实表。媒体摘要通过现有`platform.media.product-read`身份读取，platform权威校验BOUND状态、VOUCHER_PRODUCT归属和封面/详情用途，不发生跨库Join或事实复制。

首次VM验收用真实MySQL发现product没有注册MyBatis-Plus分页拦截器，`selectPage`未按`size`下推；已加入3.5.17同版本`mybatis-plus-jsqlparser`和MySQL分页拦截器，依赖树解析JSqlParser 5.2。最终`90e01ed`完成14组检查：角色和账号状态、门店隔离、状态/券型/关键词筛选、真实分页和倒序、完整商品及媒体顺序、跨店隐藏、实际双服务OpenAPI、Gateway内部路径隔离、merchant/platform中断恢复、V1/V2不变、三库夹具清理、上一版本回滚与当前恢复、只读根和唯一Gateway 18080均通过。两个GET接口标记“已实现”；商户写管理及阶段12其他能力仍未实现。证据见`docs/verification/product-merchant-read.json`和实际OpenAPI。

## 2026-10-22 product商品编辑媒体前置（已实现）

`PUT /v1/merchant/voucher-products/{productId}`继续标记“开发中”。已实现并完成VM验收的platform V6团购商品媒体准备、提交、回滚和恢复查询协议，以及`platform.media.product-write`独立服务范围；公开完整快照更新、product本地事务和审计Outbox尚未接入，因此当前不能把编辑接口标记为已实现。

协议使用版本化`product-media-v2`身份并保留v1只读身份供旧镜像回退。准备阶段只绑定新增临时媒体并保存前后集合；product本地事务成功后才确认并清理移除项，失败则恢复本次新增项。媒体文件、内部HTTP和对象删除不进入product数据库事务。本地infrastructure 32项（7项环境跳过）、clients 29项和platform 78项（19项环境跳过）通过；VM已完成V6前向迁移、9项专项、完整platform回归、上一镜像回退和当前恢复；前置协议标记“已实现”，公开PUT仍保持“开发中”。

## 2026-10-22 product商户商品完整快照编辑（已实现）

公开`PUT /v1/merchant/voucher-products/{productId}`、完整更新DTO、OpenAPI和product编排已接入。服务保持单体的门店隔离、TENANT/MANAGER权限、DRAFT/REJECTED可编辑状态、精确版本、券型不可变、平台补贴保留、库存重置、完整子表替换及错误码。product本地事务锁定商品并条件更新`voucher_product`，完整替换套餐、详情、标签和三类券规则，同时写更新审计Outbox与`command_deduplication`媒体恢复凭据。

跨服务媒体使用已验收的V6准备/提交/回滚协议。远程调用均在product事务外；本地失败回滚准备，本地已提交但提交响应不确定时按商品源版本、账号和请求SHA-256恢复同一operationId。platform审计白名单已增加`MERCHANT_VOUCHER_DRAFT_UPDATED`。本地infrastructure 32项（7项环境跳过）、clients 29项、platform 78项（19项环境跳过）和product 41项测试及聚合编译通过。

VM提交`a229c5d`完成11组检查：真实Gateway权限和跨店隐藏、REJECTED恢复DRAFT、平台补贴保留、七表完整覆盖、更新审计Outbox、媒体恢复回执、已完成请求旧版本409、冲突与缺失媒体无写入、platform中断失败关闭与恢复、RocketMQ审计恰好一次进入platform Inbox、实际OpenAPI、内部路径隔离、V1/V2和V6不变、夹具清理、上一版本回滚与当前恢复、只读根及唯一Gateway 18080均通过。公开PUT标记“已实现”；阶段12因删除、复制、提交审核、上下架、管理员审核、库存、销量和交易快照仍未迁移而继续“开发中”。证据见`docs/verification/product-draft-update.json`。

## 2026-10-22 product商户提交审核（已实现）

已本地接入公开`POST /v1/merchant/voucher-products/{productId}/submission`。product在单库短事务中锁行、校验DRAFT与精确版本、读取套餐明细并执行单体完整性规则；成功时写PENDING、清空销售状态、重置可用库存、保存提交幂等事实、提交时间和新版本，同时追加`MERCHANT_VOUCHER_SUBMITTED`审计Outbox。同一商品版本的同键同指纹请求返回既有结果，异键、异指纹、状态和版本冲突保持原409错误语义。

定向24项测试通过；完整聚合回归通过infrastructure 32项（7项环境跳过）、clients 29项、platform 78项（19项环境跳过）和product 50项，platform审计白名单已接收提交动作。VM镜像`80282de`完成12组检查：资料不完整无状态变化，角色、账号和门店隔离，幂等头与版本校验，同键并发只写一份PENDING事实和一条提交Outbox，同请求重放与异键/异指纹冲突，事务已提交但platform响应中断后的同键恢复，RocketMQ事件只进入一次platform Inbox和审计表，实际OpenAPI、Gateway内部路径隔离、V1/V2与V6迁移历史、夹具清理、上一镜像回滚、当前镜像恢复、只读根及唯一Gateway 18080均通过。本接口标记“已实现”，阶段12仍为“开发中”。删除草稿未在本切片实现：trade下单尚未迁移时，跨服务先查后删无法排除并发订单，必须在后续用Seata短全局事务或trade删除栅栏与下单互斥后再对齐。证据见`docs/verification/product-submission.json`。

## 2026-10-22 product平台补贴治理（已实现）

目标接口为`PUT /v1/admin/voucher-reviews/{productId}/platform-subsidy`。product实时向identity校验管理员`VOUCHER_REVIEW`权限，在本地短事务锁定自有商品，保持单体的精确版本、0至100000000分、商家补贴与平台补贴合计不超过售价、0取消补贴及不限审核状态规则。成功只更新`platform_discount_amount`和`version`，同时追加`VOUCHER_PLATFORM_SUBSIDY_UPDATED`管理员审计Outbox；历史订单和用户券快照不回写。本地聚合回归通过infrastructure 32项（7项环境跳过）、clients 29项、platform 79项（19项环境跳过）和product 58项。

VM提交`a58d346`完成12组检查：管理员认证和`VOUCHER_REVIEW`权限、参数与不存在商品、售价与补贴合计、精确版本、成功设置与0取消、同版本并发单写、identity停机前置失败且商品无写入、3条Outbox经RocketMQ恰好一次进入platform Inbox和审计表、实际OpenAPI、Gateway内部路径隔离、product V1/V2与platform V6不变、夹具清理、上一`80282de`版本回滚及当前恢复、只读根和唯一Gateway 18080均通过。本接口标记“已实现”，阶段12仍因管理员审核列表、详情、通过、驳回、上下架、库存、销量及交易快照未完成而保持“开发中”。证据见`docs/verification/product-platform-subsidy.json`。

## 2026-10-22 product管理端商品审核查询（已实现）

目标迁移 `GET /v1/admin/voucher-reviews` 与 `GET /v1/admin/voucher-reviews/{productId}`。product继续通过identity实时校验管理员 `VOUCHER_REVIEW` 权限，只读自身商品七表；merchant新增同一 `merchant.shop.product-read` 范围下的批量门店与TENANT主账号最小快照，列表单次批量读取，避免逐商品跨服务调用；详情媒体继续由platform权威返回。筛选、关键词归一、`submitted_at,id`倒序、页码范围、字符串ID、销售状态重算、缺失门店兼容和单体三类专属规则字段为空的响应均保持基线。

内部批量GET将实际查询字符串纳入Ed25519签名，固定最多100个正整数门店ID，不携带外部Bearer、Seata XID或幂等键。本地完整聚合回归通过infrastructure 32项（7项环境跳过）、clients 30项、merchant 147项和product 65项。VM提交`b365938`完成14组检查：管理员权限、筛选、稳定排序分页、有效销售状态、完整三库详情与有序媒体、单体空字段、参数和缺失错误、identity/merchant/platform停机失败关闭与恢复、GET无事实写入、实际OpenAPI/Knife4j、非目标UI关闭、Gateway内部路径隔离、V2/V4/V6迁移、夹具清理、上一merchant/product镜像回滚和当前恢复、只读根及唯一Gateway 18080均通过。两条公开接口标记“已实现”，阶段12仍因管理员通过/驳回、删除/复制/上下架、库存、销量和交易快照未完成而保持“开发中”。无DDL、Flyway、依赖、消息或写事务变化；证据见`docs/verification/product-admin-review-read.json`。

## 2026-10-22 product管理端商品审核决策（已实现）

已本地接入`POST /v1/admin/voucher-reviews/{productId}/approval`与`POST /v1/admin/voucher-reviews/{productId}/rejection`。product实时校验identity管理员会话和`VOUCHER_REVIEW`权限，在本地短事务锁定PENDING商品，以`productId|version|decision|reason`的SHA-256指纹保持单体幂等语义；状态、版本、审核人、时间、原因和审计Outbox原子提交。审核通过仍按单体既有执行顺序把`sale_status`写为空，不擅自改为自动上架；驳回原因在写入和指纹计算前去除首尾空白。

历史审核人显示名通过identity的`identity.admin.summary`最小摘要读取，product专用v2服务身份只持有`identity.admin.verify`与`identity.admin.summary`，不传播外部Bearer。若商品事务已提交而摘要响应失败，同幂等键可重放已提交结果，不会重复状态推进或审计。platform审计白名单已加入`VOUCHER_APPROVED`与`VOUCHER_REJECTED`。本地product 74项、platform 79项（19项环境跳过）、clients 30项及infrastructure 32项（7项环境跳过）通过。

## 2026-10-22 product商户商品下架（已实现）

已接入`POST /v1/merchant/voucher-products/{productId}/off-sale`、`offSaleMerchantVoucherProduct`操作ID、版本和最长500字原因DTO及8至128位幂等键。merchant实时会话校验在事务前完成；product本地事务按门店锁行，只允许APPROVED且销售状态为空、ON_SALE或SCHEDULED的商品推进为OFF_SALE，并原子保存版本、幂等事实与`MERCHANT_VOUCHER_OFF_SALE`审计Outbox。platform只接受MERCHANT/VOUCHER_PRODUCT的该固定动作。

单体源码会把64位基础摘要继续拼接动作和原因后写入`char(64)`，非空原因与结构真源不兼容。微服务对完整语义串再次SHA-256，外部同键重放、异请求冲突、状态机、权限和错误码不变。定向27项与完整infrastructure 32项（7项环境跳过）、clients 30项、platform 79项（19项环境跳过）、product 83项测试通过。首次VM调用确认product使用正确的`product-merchant-session-v1`身份，但merchant运行配置尚未装载对应公钥，接收方按设计以401失败关闭且未产生业务写入；部署编排已把复用原镜像的merchant信任配置纳入定向更新、回滚和容器隔离检查。第二次运行已越过权限与写入阶段，发现MySQL `JSON_UNQUOTE`会把JSON null读取为字符串`null`；验收改为同时核对JSON类型和值，并继续核对platform最终审计列的SQL NULL或原始字符串。

VM提交`7dd94ea`完成14组检查：401/403与跨店隐藏、参数和陈旧版本无写入、三种可下架状态、空值/500字/空白原因、重放与冲突、同键并发单写、merchant故障关闭、platform停机期间商品提交及RocketMQ恢复后Inbox和审计恰好一次、实际OpenAPI/Knife4j、Swagger UI关闭、Gateway内部路径隔离、product V1/V2、merchant V4与platform V6、10个商品夹具和5个审计事件清理、三服务上一版本回滚和当前恢复、只读根与唯一Gateway `18080`均通过。当前product与platform使用本提交构建的SHA镜像，merchant复用已验证镜像并加载最小服务身份信任；根盘经清理Docker构建缓存后为84%，未删除任何数据卷。接口标记“已实现”，阶段12仍因删除、复制、上架、库存、销量和交易内部能力未完成而保持“开发中”。证据见`docs/verification/product-off-sale.json`。

## 2026-10-23 product商户草稿删除（已实现）

已迁移`DELETE /v1/merchant/voucher-products/{productId}`。product先校验merchant实时会话、门店归属及“从未提交的DRAFT”状态，再使用独立`trade.product-order.read`服务身份同步读取trade权威订单存在性；只接收`productId + hasOrders`最小DTO，trade不可用时失败关闭，不以本地投影替代。已有任意订单继续返回`VOUCHER_PRODUCT_HAS_ORDERS`，跨店继续按不存在处理。

无订单时，product先用platform既有券媒体准备协议锁定空目标集合，再在本地事务删除六张商品子表和`voucher_product`，原子追加`MERCHANT_VOUCHER_DRAFT_DELETED`审计Outbox与临时媒体恢复凭据；提交后确认platform释放媒体。媒体确认结果未知时保留恢复凭据，重试只收敛同一删除操作，确认成功后移除凭据，使普通重复删除继续保持404。未新增表或Flyway；单体对应基线10项及微服务clients 31项、trade 4项、platform 79项（19项环境跳过）、product 89项测试和服务边界检查通过。

VM最终运行`7bf2c29`的product、trade和platform镜像，完成12组检查：权限、账号状态、跨店隐藏、非法ID、状态限制、trade真实订单阻断、trade与platform停机失败关闭、恢复后自动收敛、七张商品事实表删除、媒体空目标提交、普通重复删除404、RocketMQ Inbox与审计恰好一次、三服务实际OpenAPI/Knife4j、Gateway内部路径隔离、product/trade V2与platform V6、四库夹具清理、旧镜像回滚和当前恢复、只读根及唯一Gateway 18080均通过。首次成功路径暴露部署清单回退到`product-media-v1`只读身份，已显式恢复`product-media-v2`读写身份及platform合并信任后复验通过。接口标记“已实现”；媒体提交响应丢失仅完成本地自动化测试，VM断电、多Broker故障切换和TLS仍未验证。证据见`docs/verification/product-delete.json`。

## 2026-10-23 product商户商品复制（已实现）

已迁移`POST /v1/merchant/voucher-products/{productId}/copies`。product实时校验ACTIVE的TENANT/MANAGER及门店范围，允许复制任意审核和销售状态的同店源商品。目标使用预分配全局Long ID，在product本地短事务复制主表、套餐项、详情分段、标签与三类券规则，并把平台补贴、销量、库存、审核、销售、提交和审核人事实重置为新草稿语义；标题保持`（副本）`后缀和120字符截断。商品事实与`MERCHANT_VOUCHER_DRAFT_COPIED`审计Outbox原子提交，审计原因保留源商品ID。

platform仅向`platform.media.product-write`身份开放复制命令，按源商品归属和用途读取私有对象，为目标创建不同媒体ID与object key，再复用V6准备/提交/回滚协议绑定目标商品。源媒体上传人不作为复制授权条件，同店另一名MANAGER可复制；新媒体上传人记录当前操作者。对象读写和内部HTTP均在product事务外，platform不可用时在product写入前失败关闭。

首轮VM验收发现Feign签名白名单漏掉复制路径，请求在product进程内被拒绝且未到达platform；`4f62baa`补入精确路径与真实HTTP正文/幂等键签名测试。最终11组检查验证401/403/跨店404/非法ID、已审核在售源商品跨员工复制、显式目标ID、七表完整快照、生命周期重置、三个独立媒体对象字节、源对象不变、RocketMQ Inbox与审计恰好一次、platform停机无product写入、实际双服务OpenAPI、Knife4j、Gateway内部隔离、V2/V6、全部夹具清理、上一版本回滚和当前恢复、只读根及唯一Gateway 18080。证据见`docs/verification/product-copy.json`。进程在媒体准备与product提交之间被强杀、断电、多Broker切换和TLS仍未验证；阶段12因上架、库存、销量和交易内部能力继续“开发中”。

VM提交`c0453a5`完成13组检查：真实权限和参数校验、陈旧版本无写入、通过后空销售状态、驳回原因归一、第二位管理员重放仍返回原审核人、异键/异指纹/相反决策冲突、通过与驳回并发单写、identity停机前置失败、三条审核Outbox经RocketMQ恰好一次进入platform Inbox与审计表、实际OpenAPI/Knife4j、Gateway内部路径隔离、product V1/V2与platform V6不变、夹具清理、上一版本回滚、当前恢复、只读根及唯一Gateway 18080均通过。两条接口标记“已实现”，阶段12仍因删除/复制/上下架、库存、销量和交易快照未完成而保持“开发中”。证据见`docs/verification/product-review-decision.json`。

## 2026-10-23 product交易权威能力（已实现）

已实现待验收的四条内部能力：购买快照、库存预占、库存返还和支付后销量确认。购买快照只返回product自有价格、补贴、限购、库存、销售期、有效期和版本事实，不在product代替merchant判断门店活动状态，也不代替trade统计用户历史购买量。库存预占SQL保持单体的APPROVED、ON_SALE、销售期与库存条件更新，并在减至0时推进SOLD_OUT；返还保持SOLD_OUT恢复ON_SALE；销量确认只追加sold_count。

调用仅允许roamly-trade的`product.trade.read`或`product.trade.write`范围，Ed25519签名绑定方法、精确路径、追踪、幂等键和正文，nonce写product自有`command_deduplication`并独立提交。三个写命令以调用方、命令类型和业务幂等键去重，相同键异数量返回409，成功回执与商品更新在同一product本地事务。未增加Flyway、业务表或跨库访问。本地infrastructure 32项（7项环境跳过）、clients 33项和product 103项通过。

首次VM部署因多构造器没有显式指定生产构造器而未健康，已自动回滚并增加唯一`@Autowired`构造器约束。第二次真实预占暴露单体Mapper在MySQL从左到右赋值规则下会对无符号库存二次做减法；处理顺序调整为先按扣减前库存判断SOLD_OUT、再扣库存，业务结果不变。最终`e3d49ce`完成12组检查：服务身份与Bearer隔离、最小购买快照、nonce重放、条件预占与售罄、业务幂等、返还与销量、状态/参数/缺失失败、双请求并发单赢家、真实MySQL回执、实际OpenAPI/Knife4j、Gateway隔离、V2不变、夹具清理、旧版本回滚、当前恢复、只读根和唯一Gateway 18080均通过。证据见`docs/verification/product-trade-authority.json`；Seata参与、trade公开下单、进程强杀、断电、多实例重试和TLS仍未验证。

单体没有商户“上架”公开接口：审核通过实际保留空`sale_status`，现有公开销售治理只有下架。微服务不会新增上架业务动作；计划表中的“上下架”按真实基线收敛为已实现的下架及本内部库存状态推进。

## 2026-10-23 trade订单确认只读编排（已实现）

已迁移`POST /v1/voucher-products/{productId}/order-confirmations`。trade先校验identity消费者会话，再以三套独立服务身份读取product购买快照和merchant门店营业状态，并只读自身订单与用户券汇总历史限购。商品售价、商户补贴、平台优惠、最大购买数量和15分钟支付窗口保持单体算法；确认不创建订单、不预占库存、不要求幂等键，远程调用不进入本地或Seata事务。任一权威依赖不可用均返回明确503，不使用投影执行购买判断。

本地infrastructure 32项（7项环境跳过）、clients 34项、merchant 149项和trade 11项通过；依赖树确认Spring Cloud OpenFeign 5.0.3与Feign 13.6.1单版本。VM提交`7415933`完成11组检查，覆盖真实登录和Gateway、金额及限购、退款券订单排除、400/401/404/409、零写入、实际OpenAPI/Knife4j、内部路径隔离、identity/product/merchant逐一停机失败关闭与恢复、trade V2、夹具清理、旧版本回滚、当前恢复、只读根和唯一18080端口。该接口标记“已实现”；正式下单已在后续子项实现，阶段14仍等待延迟关单和XXL-JOB补偿。证据见`docs/verification/trade-order-confirmation.json`。

## 2026-10-23 trade正式下单全局事务（已实现）

公开订单创建、Redisson用户商品锁、业务幂等、正式限购、商品版本化库存预占、订单不可变快照和带XID的`OrderCreated` Outbox已完成本地实现。trade保持唯一编排方，identity、merchant与product权威校验位于全局事务前；Seata短事务仅覆盖product库存分支和trade订单/Outbox分支，消息发送仍在事务外。

本地回归通过infrastructure 32项（7项环境跳过）、clients 34项、product 105项和trade 27项。VM提交`f929d2c`完成11组验收：真实Seata提交、trade写入失败触发product库存与命令回执回滚、不同用户争抢末库存仅一人成功、同键重放与异指纹冲突、正式限购、Seata停机失败关闭、undo与协调器活动行清理、实际OpenAPI/Knife4j、V2迁移、四库夹具清理、旧镜像回滚与当前恢复、只读根和唯一18080端口均通过。缺少幂等头继续与单体一致返回400/`INVALID_PARAMETER`。该公开创建切片标记“已实现”；阶段14仍因延迟关单和库存返还补偿缺失保持“开发中”。证据见`docs/verification/trade-order-create.json`。

## 2026-10-23 测试虚拟机存储恢复（已实现）

虚拟机重启后已确认Docker构建元数据损坏、旧容器可写层丢失及MySQL 8.4数据目录异常。恢复过程保留原命名卷并建立物理副本，从固定MySQL 8.4.11只读强制恢复实例导出九个业务库和两个Seata探针库，再写入新的恢复卷；Seata协调库按已提交脚本重新初始化。RocketMQ仅有`timermetrics`及其备份损坏，原文件已归档并由同版本隔离实例生成的空计数元数据替换，Broker恢复健康且断电前消息仍可查询。

恢复Loki/Alloy时发现持久卷内Docker日志位置文件在异常重启后被截断，Alloy按设计拒绝启动。部署脚本现在先把无效YAML原样归档到同一专用卷的`recovery`目录，再只重建采集游标；Loki日志数据卷和业务数据不受影响。有效或不存在的位置文件不会被修改。

XXL-JOB调度配置已从逻辑备份恢复，损坏的`xxl_job_log`历史行无法恢复，系统表由固定官方DDL补建。部署脚本只允许官方八张系统表的子集，并仅创建缺失表；发现额外表立即拒绝。四项本地回归及VM八表、Admin、九个任务定义和identity/merchant/platform执行器注册均通过。

最终恢复后21个容器均健康或通过专用运行端点，Prometheus七目标、Alertmanager路由、Loki采集/脱敏/持久化、Tempo OTLP写入/查询和Grafana三数据源均重新验收；只有Gateway发布18080。MySQL原卷、RocketMQ原Store卷和全部业务卷保留，恢复档案未删除。本子项标记“已实现”；断电一致性、异机备份恢复和丢失的XXL-JOB历史日志仍未验证或不可恢复。证据见`docs/verification/vm-storage-recovery.json`及各组件最新部署证据。

## 2026-10-23 trade过期关单补偿（已实现）

单体审查发现过期关单通过类内自调用绕过事务，且返库更新为0后订单取消状态仍可能提交；手工取消也忽略了返库结果。单体已改为每单独立显式事务并在返库失败时回滚，相关12项测试通过，提交为`e0be225`。

微服务每批最多扫描100笔过期订单。每笔订单由独立Seata短全局事务条件推进`PENDING_PAYMENT → CANCELED`，通过product幂等命令返还库存，并在trade同一本地分支追加`OrderClosed` Outbox；支付竞态先改变状态时条件更新为0，不发送返库命令。trade V3增加`status + payment_expire_time + id`复合索引，避免30秒任务全表扫描。XXL-JOB执行器仅在显式配置后启用，固定每30秒串行扫描，单笔失败回滚并保留到下一轮，其余订单继续处理。

首次VM故障恢复发现后台线程自造的Trace ID会被Feign观测层替换，导致签名校验401；内部调用已改为继承XXL-JOB活动Trace ID。最终提交`7b5c922`构建镜像完成7组真实检查：trade V3索引、执行器注册和30秒串行配置、product停机触发Seata完整回滚、恢复后订单取消/库存返还/`OrderClosed`全局提交、重复扫描不二次返库、失败与恢复日志及调度持续启用、上一版本回滚与当前版本恢复。恢复验证等待当前实例产生新的注册心跳，避免接受旧执行器记录。夹具全部清理，trade/product健康，容器只读根保持且仅Gateway发布18080。证据见`docs/verification/trade-order-expiry.json`。本补偿子项标记“已实现”；阶段14因15分钟RocketMQ延迟关单仍未接入而继续“开发中”。

## 2026-10-23 trade十五分钟延迟关单（已实现）

订单创建的trade本地分支现在同时追加`OrderCreated`到`roamly.domain-event`和`OrderCloseScheduled`到`roamly.order-delay`，两条事件共用订单聚合ID、全局XID和15分钟支付截止时间。全局事务结果明确提交后，专用发布器才可领取延迟事件，并把数据库中的绝对截止时间写入RocketMQ 5.3.1消息投递时间；Broker接受后才确认Outbox。发送失败保留原eventId、租约和attempts，由5秒XXL-JOB任务再次唤醒，原30秒数据库扫描继续作为兜底。

消费端只接受`roamly-trade`生产的`OrderCloseScheduled`完整信封，并在trade本地事务和Seata全局事务内先写`event_consumption`，再按数据库权威截止时间条件关单、调用product幂等返库并追加`OrderClosed`。重复eventId直接确认；未到数据库截止时间返回重试；已支付、已取消或不存在的订单只记录终态消费，不返库。既有MySQL `TIMESTAMP`列为秒精度，新订单和延迟事件统一按秒保存；消费者按数据库秒精度比较，也能接收修复前已提交但仍处于同一秒的小数秒事件。

本地完整回归通过infrastructure 33项（7项环境测试跳过）、clients 34项和trade 45项，延迟传输、双Outbox、绝对时间、重复消费、提前投递、终态订单和事务回滚均有测试；依赖树确认RocketMQ client、ACL、common和remoting统一为5.3.1。Delay类型Topic、专用生产/消费ACL、真实定时投递、Broker中断恢复、product中断回滚和实际XXL-JOB注册均已完成VM验收，本子项与阶段14标记“已实现”。统一固定死信Topic和人工重放仍属后续阶段6/20范围。

首次VM启动门禁定位到运行时依赖冲突：RocketMQ ACL 5.3.1传递的Protobuf 3.20.1覆盖了Spring Boot 4.0.8 OTLP链路所用`opentelemetry-proto` 1.8.0-alpha要求的4.32.0，导致缺少`RuntimeVersion$RuntimeDomain`。根依赖管理现将`protobuf-java`和`protobuf-java-util`统一为4.32.0；identity、platform、product和trade依赖树均只解析该版本，相关聚合测试通过。真实trade启动和延迟链路仍待以此提交重新部署验证，因此状态不提前改为“已实现”。

第二次VM启动门禁发现延迟消费者同时保留生产与测试构造器但未显式选择注入构造器，Spring按无参方式实例化失败；生产构造器现使用`@Autowired`，并增加反射回归测试防止同类装配缺陷回归。infrastructure 33项（7项环境跳过）、clients 34项和trade 45项通过；VM完整链路仍待下一提交复验。

第三次VM门禁确认Broker按绝对时间投递且消费者收到并重试，但`payment_expire_time TIMESTAMP`落库时截断小数秒，事件仍携带毫秒，微秒比较将合法消息误判为截止时间不一致。订单创建和验收夹具现统一秒精度，消费者按结构真源精度比较；Inbox消费者名同时统一为实际消费组`roamly-trade-order-delay-consumer`。业务上的15分钟期限、状态机和错误码不变，修复版本待VM复验。

第四次VM门禁已实际完成准时关单、Inbox去重、`OrderClosed`和库存返还，失败仅来自验收脚本用小写命令类型查询product回执；product实际契约为`PRODUCT_STOCK_RESTORE`，与既有过期扫描证据一致。查询与夹具清理条件已修正，应用事实未回滚异常且旧镜像按门禁恢复，完整三组故障链路仍待复跑。

最终提交`745a223`构建镜像完成8组VM检查：5秒投递任务与30秒扫描同时保留；短时等价夹具在截止前不可见、截止后只关单一次；Broker停机时原Outbox事件保留，恢复后按原eventId完成；product停机时Inbox、订单和返库由Seata整体回滚，恢复后Broker重试只提交一次；重复窗口不二次返库；夹具清零；上一trade镜像回退及当前镜像恢复；只读根和唯一Gateway `18080`均通过。trade、product、Broker、NameServer和Gateway最终健康，受限trade日志133行无ERROR/Exception及消息密钥命中。证据见`docs/verification/trade-order-delay.json`和`trade-deployment.json`。本子项及阶段14标记“已实现”；完整15分钟墙钟等待、固定死信重放、进程强杀、断电、多实例重试风暴和TLS仍未验证。

## 2026-10-23 trade支付准备（已实现）

新增单体原路径`POST /v1/users/me/orders/{orderId}/payments/prepare`和相同`VoucherPaymentVO`结构。trade先通过identity校验消费者会话，再以`orderId + userId`读取自身订单最小快照；外部不能读取他人订单。只有未超过数据库支付截止时间的`PENDING_PAYMENT`订单可以返回支付能力，`MOCK`、`WECHAT`和`DISABLED`三种模式及提示保持单体语义。该接口不创建支付记录、不改变订单、不发券、不累计销量也不写账本。

单体同时修复不同支付幂等键并发时可能形成多条成功支付事实的缺陷：支付事务先以`FOR UPDATE`锁定所属订单，再检查当前幂等键和既有成功支付。微服务支付确认将以此修正后的并发规则为基线。本地回归通过infrastructure 33项（7项环境跳过）、clients 34项和trade 51项。提交`9bc70f1`完成9组VM检查：真实消费者会话、MOCK响应、订单归属/状态/期限/认证错误、订单/券/Outbox零写入、identity故障闭合与恢复、Flyway V3、夹具清理、上一镜像回滚及当前镜像恢复、只读根和唯一Gateway端口均通过；实际OpenAPI成功信封已解析为`ResultVoucherPaymentVO -> VoucherPaymentVO`，Knife4j可用。最终镜像为`sha256:708de423eeadc8112a6876a20471cd9c95f58fa5042907a750c2e5db8282f3bd`，证据见`docs/verification/trade-payment-prepare.json`。本子项标记“已实现”，阶段15仍为“开发中”。

## 2026-10-23 finance运行基线（已实现）

`roamly-finance`由占位聚合模块升级为独立Boot 4.0.8应用，固定使用`roamly_finance`数据库和`roamly_finance`账号，启用自身V1/V2 Flyway、MyBatis-Plus、Nacos发现、Seata 2.5.0客户端配置、Actuator/Prometheus/OpenTelemetry及Knife4j/OpenAPI。Seata默认关闭，只有部署环境显式启用后才参与全局事务；数据库清理始终禁用。

本切片不提供支付、退款、账本或结算Controller，也不写任何资金事实。3项运行契约测试和依赖树检查通过；提交`8680cef`构建镜像后完成11项VM验收：健康、空业务OpenAPI、Knife4j、无支付命令、Gateway内部路径拒绝、独立表集、Flyway V1/V2、finance账号跨库拒绝、Nacos单实例、首次停机回滚和当前恢复、只读根/受限日志/唯一Gateway端口均通过。9张资金业务表保持空，最终镜像为`sha256:2bead72594681219f0435e266e837745c303bec48426e4362b3ba288942ef70d`。运行基线标记“已实现”，finance与阶段15因业务能力未完成继续标记“开发中”。

## 2026-10-25 finance支付事实边界（开发中）

新增只允许`roamly-trade`调用的`POST /internal/v1/payments/captures`。失败Mock支付事实、业务幂等回执和nonce都只写finance库；成功分支必须携带活动Seata XID，并在源码中与唯一`PAYMENT_FROZEN/CREDIT`账本同一本地分支。V3生成列和唯一索引把成功、部分退款、已退款统一视为一个完成支付生命周期，避免不同幂等键生成第二条完成事实。

本地infrastructure 33项（7项环境跳过）和finance 16项通过。首次VM启动暴露缺少Long ID生成器并自动恢复旧镜像，第二次仅暴露验收工具对结构化JSON响应的解析缺口；修复后的`8169154`完成13组VM检查，覆盖签名与Bearer隔离、失败事实、幂等、XID门禁、V3唯一冲突、OpenAPI、数据库隔离、夹具清理、旧镜像回退和当前恢复。最终镜像为`sha256:b3e81827d4b0b5bac432c7daf9cfb18fcca0905edc89e3ff571ccba1822eed55`。成功支付Seata分支、冻结账本事实、trade订单推进、发券和销量未验证，因此接口与阶段15仍为“开发中”。

## 2026-10-25 trade支付全局编排（已实现）

新增原公开路径`POST /v1/users/me/orders/{orderId}/payments`和单体一致的请求、响应及幂等键约束。trade先以消费者会话和订单归属读取自身事实，再通过专用Ed25519客户端只读解析finance的“当前键事实或订单完成事实”；首次事实优先于状态、期限和Mock场景判断，因此相同键把失败改成成功仍返回首次失败，不会误报冲突或重复发券。公开幂等键按订单派生为64位内部键，既避免不同订单共用公开键相互冲突，也不向日志或路径暴露原键。

新支付进入10秒Seata短全局事务：trade以`FOR UPDATE`锁定所属订单并再次解析支付事实，finance追加`SUCCEEDED`和唯一`PAYMENT_FROZEN/CREDIT`，trade条件推进`PENDING_PAYMENT→PAID`并按订单数量补齐`user_voucher`，product幂等增加销量，trade同一本地分支追加`PaymentSucceeded`、`VoucherIssued`和`PAYMENT_UPDATED` Outbox。任一分支失败全部回滚；失败Mock只形成FAILED支付事实，不推进订单、发券、销量或账本。有效期、次卡总次数和四项金额按单体口径保存，金额除不尽的余数进入最后一张券。

VM第三次门禁证明事务外首次支付事实解析成功，但订单行锁后的二次解析被finance以403拒绝：Seata为该请求附加了当前`TX_XID`，旧白名单只允许无XID读取。不能删除二次解析，否则不同公开幂等键可在第一次读取后并发穿透。客户端现显式传入并签名当前XID；Seata可能再附加一个同值头，finance将同值重复头归一为一个逻辑XID并拒绝任何冲突值。仍拒绝外部Bearer、查询串、正文和幂等头。事务外读取继续不带XID，事务内读取加入同一短事务上下文。

第五次VM门禁已通过事务内只读解析并进入finance成功支付分支，随后由Seata 2.5.0的`MySQLSelectForUpdateRecognizer`拒绝`LEFT JOIN ... FOR UPDATE`并触发全局回滚。finance现先以单表`payment_transaction ... FOR UPDATE`锁定完成支付生命周期，再在同一本地/全局事务中单独读取`fund_ledger_entry`门店归属；锁顺序、完成事实唯一性和门店一致性校验不变，仅规避Seata不支持的SQL形态。失败运行已清理夹具并自动恢复上一健康镜像，修复仍待VM复验。

拆分后的本地回归通过infrastructure 33项（7项环境跳过）和finance 20项，新增源码契约测试固定锁定SQL必须为单表且账本归属另行读取；无Flyway、OpenAPI或公开接口变化。

第六次VM运行已通过成功支付、同键/跨键重放、失败支付、注入末端分支回滚与同键恢复、实际OpenAPI等业务断言，只因紧接请求后的事务清理检查触发验收回退。第七次诊断确认两阶段回滚在请求内成功完成，trade、finance、product三库`undo_log`以及Seata `branch_table/lock_table`均为零；仅`global_table`保留一条状态为回滚中的`roamly-pay-voucher-order`会话，并由协调器`SyncProcessing`在约70秒后自然清除。验收现最多等待120秒并同时门禁六类活动行，不删除记录、不放宽最终清零要求；待复跑形成正式证据。

提交`55d9c07`最终完成10组VM检查：成功支付在返回前原子提交订单、支付、两张次卡券、销量、冻结账本及三类Outbox；同键改变场景和跨键请求复用唯一完成事实；失败Mock只保存FAILED事实；末端trade分支故障回滚finance、trade和product后可用原键恢复；实际OpenAPI、Nacos当前实例、三库undo及协调器活动行清零、上一支付版本回滚、当前镜像恢复、只读根、受限日志和唯一Gateway端口均通过。最终trade镜像为`sha256:027d9b0897247fe07740f404d77552077ba207ab8c49f1b19afd91093912db9c`，finance镜像为`sha256:495444e380df6af94234e14a7d9ef3f44e9e94a03c2f6970b9ff3e514c661067`，证据见`docs/verification/trade-payment.json`。随后用真实延迟Topic和XXL-JOB分别固定支付先锁订单、关单先推进两种顺序；两种结果的订单、券、支付、销量、账本、Outbox、Inbox和product命令均无混合事实，三库undo与协调器活动行最终全零，证据见`docs/verification/trade-payment-race.json`。阶段15标记“已实现”；进程强杀、断电、多实例重试风暴和TLS仍属后续运行韧性范围。

竞态验收准备发现当前trade的延迟Outbox会被XXL-JOB领取但Broker发送以`IllegalStateException`保留重试。为避免为了诊断输出Broker地址、签名、凭据或请求正文，延迟发布器新增白名单化失败码，只暴露Broker未接受、发送中断、生产者未运行或RocketMQ客户端响应码。infrastructure 33项（7项环境跳过）、clients 35项和trade 62项通过；本变更不改变重试、业务状态、OpenAPI、Flyway或消息载荷，待部署后继续收敛运行原因。

安全失败码版本首次部署通过支付业务门禁，但跨版本步骤仍固定断言“上一版不含支付路由”；当前上一版已是支付验收版本，导致工具误报并恢复`986402d`。部署门禁现根据上一版`paymentOrchestrationVerified`证据判断支付路由应存在或缺失，继续要求trade与finance路由成对一致，不放宽回滚或当前版本恢复检查。

finance命令指纹移除仅决定Mock结果的`scenario`和客户端发生时间，保留订单、用户、门店、金额和渠道，修正“同一键改变场景应复用首次事实”的单体兼容缺陷；新增签名只读解析端点，不创建支付、账本或命令回执。源码未新增Flyway。验证通过infrastructure 33项（7项环境跳过）、clients 35项、trade 62项和finance 20项；真实Gateway、OpenAPI、三库原子提交、分支失败回滚、镜像回滚及支付/关单双向竞态均已通过，阶段15标记“已实现”。

## 2026-10-27 阶段17退款渠道执行与恢复（已实现）

2026-11-16运行韧性准备：Mock退款与结算渠道增加`SLOW_ONCE`确定性故障注入，首次尝试只延迟事务外渠道调用，恢复尝试继续复用原幂等键并立即返回同一渠道流水号。现有业务场景、公开契约、状态机、金额、账本和Flyway不变；11项租约/Worker/Mock定向测试通过。该提交本身不代表SIGKILL恢复已验收，需以提交SHA在VM完成进程强杀、租约到期和结果单写门禁后再更新阶段17/18状态。

首次VM部署在任何故障夹具创建前因两个Mock组件同时存在生产构造器与测试便捷构造器而未健康，工具已自动恢复上一已验证V9镜像。修复移除便捷构造器并让测试显式提供延迟参数，生产组件恢复唯一构造器；新增反射门禁防止再次产生Spring装配歧义。未修改状态机、SQL或故障断言，完整VM门禁须在修复提交后重跑。

修复镜像已通过健康和新旧回滚，但第二轮门禁在SIGKILL前因验收工具把XXL任务更新发到finance业务连接而停止；MySQL以1146拒绝不存在的系统表，finally精确清理退款夹具并恢复上一V9镜像。工具现显式分离租约业务连接和XXL系统连接，并以离线源码断言固定调用目标；本次失败不包含渠道调用、强杀或资金结果，不计为业务通过证据。

第三轮真实完成退款调用中SIGKILL及原键恢复；结算调用也被SIGKILL，但进程恢复后每日02:00任务在租约未过期时只执行一次，随后不会于当天再次扫描，门禁保持`PROCESSING/retry_count=1`并按180秒超时失败。finally恢复三任务原状态、清理退款/结算夹具并回滚上一V9镜像。工具现等待MySQL明确判定原租约过期后再触发恢复任务，避免用固定sleep或放宽终态断言；第三轮不作为结算通过证据。

finance现以条件更新领取`voucher_refund_attempt`，租约默认30秒并递增实际渠道尝试次数；领取、渠道调用、结果写回分别位于独立边界，Mock或后续真实渠道调用不进入数据库或Seata事务。结果事务同时校验租约所有者和未过期时间，过期Worker不得覆盖后来持有者。`PENDING`及未耗尽的可重试失败在10秒后重试，第三次可重试失败进入`MANUAL_REQUIRED`；券保持`REFUNDING`等待人工处理，业务状态与单体一致。

成功或人工终态通过新的finance到trade签名命令，在10秒Seata事务内推进trade自有券和订单；finance同步推进执行尝试、退款主表、逐券明细、支付聚合与不可变冲回账本。结果完成时间不参与跨服务幂等指纹，恢复重放继续使用原渠道幂等键。RocketMQ只负责唤醒，Inbox重复事件仍会再次触发数据库租约以封闭“去重已提交但尚未领取”崩溃窗口；XXL-JOB有限扫描补偿消息丢失和租约超时，耗尽消息进入固定死信Topic。

本地完整回归通过infrastructure 33项（7项环境跳过）、clients 40项、trade 104项和finance 66项，编译同步通过。VM最终以提交`31a3d8c`完成真实MySQL、Seata双库提交/回滚、Broker恢复、XXL-JOB注册、实际OpenAPI、内部路径拒绝、夹具清理和跨版本回滚，本子项标记“已实现”；绝对租约P1现已完成V9专项验收，阶段17整体仍因真实渠道、强杀/多实例和全量验收而保持“开发中”。

部署基线已增加三项finance专用RocketMQ身份：事件发布者仅可发布领域、退款唤醒和实时Topic，执行消费者仅可读取退款Topic及固定消费组，死信发布者仅可写固定死信Topic；不复用platform或通用验收账号。`roamly-finance`执行器固定使用9995内网端口，`financeOutboxDelivery`每5秒有限投递，`financeRefundExecution`每10秒有限扫描且两者均串行。基础设施33项（7项环境跳过）、RocketMQ探针编译及全部Python语法检查通过；账号、ACL、任务注册和业务链路仍须在VM完成真实门禁后才能标记已实现。

阶段17定向部署门禁覆盖SUCCESS、FAIL_ONCE、DELAYED、ALWAYS_FAIL四种渠道结果、过期租约、末端finance故障的Seata双库回滚与恢复、Broker中断时原Outbox保留、同eventId重复消费、finance实时事件进入platform Inbox、实际OpenAPI、Gateway内部路径拒绝、双服务旧版回滚和当前版恢复。工具只使用高位独立夹具并按精确ID清理；11组真实VM检查已全部通过。死信查询、进程强杀、断电和多实例租约仍明确不在本次门禁内。

首次VM启动在任何业务夹具写入前失败并自动恢复上一trade/finance镜像。受限日志定位为`FinanceOutboxPublisher`同时存在运行构造器和包级测试构造器，而Spring Boot 4运行时不再替其推断唯一注入入口，因而尝试无参构造。运行构造器现显式标记`@Autowired`，新增反射回归锁定该装配契约；这不改变Outbox、RocketMQ、事务或业务状态。待本地测试和VM复跑，状态保持“开发中”。

第二次VM启动继续在夹具前被门禁拒绝并恢复旧镜像。finance历史遗留的包级`@MapperScan("com.roamly.finance")`会把新建的渠道端口接口误注册为MyBatis代理，导致真实Mock实现与假Mapper形成两个`FinanceRefundGateway` Bean；finance实际持久化全部使用JdbcTemplate且目录内没有Mapper，因此移除无效扫描，并以运行契约测试禁止端口接口再次被扫描。该修复只消除错误容器装配，不改变SQL、事务或业务规则，待复跑。

执行器注册修复后，VM首个SUCCESS夹具暴露退款主表重试数被领取动作提前写成1。当前将两个计数口径分离：执行尝试表继续在每次取得租约时累计真实渠道调用次数；退款主表只在待定或可重试失败后累计已安排重试，首次成功保持0。验收仍按原业务口径执行，不通过修改预期掩盖偏差；修复待本地回归和VM复跑。

重试计数修复后的VM运行确认SUCCESS金额、券、订单、支付和三条账本均正确，但事件由XXL-JOB扫描完成，finance Inbox仍为0。根因是消费者运行组误用本地Inbox名称`roamly-finance-refund-execution`，与已建立的订阅组及最小权限ACL身份`roamly-finance-refund-consumer`不一致。当前统一运行消费组，保留Inbox名称不变以延续去重事实；待本地测试和VM复跑。

最终提交`31a3d8c`通过11组VM门禁：SUCCESS、FAIL_ONCE、DELAYED和三次失败转人工四种结果，过期PROCESSING租约恢复，末端finance故障下Seata回滚及原键恢复，Broker停止期间原Outbox保留并在恢复后完成，同eventId重复投递仍保持一个Inbox、一次渠道成功和三条冲回账本，finance实时事件进入platform Inbox，实际OpenAPI、Gateway内部路径拒绝、专用RocketMQ ACL、只读根、唯一18080端口及双服务跨版本恢复全部通过。trade/finance镜像分别为`sha256:a67c4d4af01e684871bce901552489a2c221f3c637712ade06b93d62ef0dfb63`和`sha256:6766179cbbfd3f67955e7120609fd77c81f60e54f7566e8719c1d23d22c1f79b`，夹具与技术记录清零，证据见`docs/verification/finance-refund-execution.json`。该次门禁未覆盖毒消息人工重放、真实渠道、强杀、断电、多实例和TLS；绝对租约已由V9专项复核，阶段17整体因真实渠道及运行韧性仍保持“开发中”。

## 2026-10-27 阶段18管理端服务费与账本查询（已实现子项）

finance已本地实现原`GET/PUT /v1/admin/commission-rules`、`GET /v1/admin/ledger-entries`和`GET /v1/admin/finance/summary`。每次请求通过identity权威会话实时校验`COMMISSION_MANAGE`，不信任Gateway透传权限。账本按`occurred_time DESC,id DESC`稳定分页，平台总览直接在finance库按单体分录口径汇总。

服务费更新复用`command_deduplication`，相同键同请求返回原回执，异请求返回409；同作用域最新规则在本地事务中锁定，`version`不匹配拒绝覆盖。单体的“已接受版本和幂等键却未使用”缺陷已同步修正。

本地聚合回归通过infrastructure 33项（7项环境跳过）、clients 40项和finance 73项。本切片未新增Flyway，finance继续为V5。

首次VM启动在业务夹具写入前被健康门禁拒绝，工具自动恢复上一健康finance镜像。原因是`AdminFinanceService`同时保留运行构造器和包级测试构造器，Spring Boot 4不为其推断唯一注入入口。运行构造器现显式标记`@Autowired`并增加反射回归；数据、接口和事务逻辑不变。

提交`7f43ff0`已完成11组VM检查：管理员认证与`COMMISSION_MANAGE`权限、默认规则与非法参数、相同幂等键重放/异指纹冲突/陈旧版本拒绝、同版本并发单赢家、真实账本排序与字符串ID、平台资金汇总、identity停机失败关闭与恢复、实际OpenAPI、Gateway内部路径隔离、finance V5及跨库拒绝、夹具清理、上一版本回滚和当前恢复、只读根与唯一Gateway 18080端口均通过。当前finance镜像ID为`sha256:7996069015cf740949fa9707f78752cdfbd3db7742905d8651b59c6facdff475`，证据见`docs/verification/finance-admin-ledger.json`、`finance-deployment.json`和`docs/openapi/finance-deployed.json`。本管理端子项标记“已实现”；商户资金查询、服务费政策、核销收入拆分、结算生成/查询/重试/导出尚未实现，阶段18整体继续“开发中”。

## 2026-10-27 阶段18商户累计资金与服务费政策（已实现子项）

finance已本地迁移原`GET /v1/merchant/finance/summary`和`GET /v1/merchant/finance/service-fee-policy`。每次请求把外部Bearer交给merchant权威会话接口，要求账号`ACTIVE`且存在正整数`shopId`；不信任Gateway身份头，不允许客户端传门店ID。累计资金只按权威门店读取finance自有不可变账本；服务费按当前时点优先门店规则、再回退平台规则和500基点内建默认值，费率文本与公式保持单体一致。

本切片不新增Flyway、依赖或跨库查询。新增finance到merchant的独立会话签名配置位，接收方仅授权`merchant.session.verify`；merchant不可用、摘要畸形或签名失败时入口失败关闭。定向12项及完整infrastructure 33项（7项环境跳过）、clients 40项、finance 81项测试零失败。

首次VM运行在业务调用前由`chk_merchant_role_binding`拒绝非法的`ACTIVE + 无门店`验收夹具，部署工具自动恢复上一merchant/finance；修正为结构允许的`VISITOR/NOT_APPLIED`后，提交`f944476`完成8组VM检查：认证与未激活门禁、两门店真实账本隔离及金额口径、门店规则优先和平台默认回退、merchant停机失败关闭与恢复、实际OpenAPI、Gateway内部隔离、merchant V4/finance V5及跨库拒绝、夹具清零、上一版本回滚与当前恢复、只读根与唯一Gateway 18080均通过。当前finance镜像ID为`sha256:be4da55ec74dc667f36a39d810bef477456629c27fb04b25b0f98aaa5aca0da7`，证据见`docs/verification/finance-merchant-summary.json`。两条接口标记“已实现”。当时今日收银尚未迁移，完整售价和补贴拆分不能从finance账本反推；该能力现已由下一小节的最小权威日汇总完成，阶段18整体继续“开发中”。

## 2026-10-27 阶段18商户自然日收银（已实现子项）

已本地实现原`GET /v1/merchant/finance/today`。finance先用merchant权威会话固定门店、请求ID和Trace，再以独立`finance-trade-summary-v1`只读身份查询trade指定门店、北京时间自然日的成功核销汇总；trade只返回去重券数、核销次数及发券时固化的售价、商户补贴、平台补贴、实付、服务费和预计收入合计，不返回订单、券或核销Entity。finance只在自身库按`processed_time`汇总成功退款主单金额，并单独对退款明细券ID去重，避免多券退款连接导致主单金额倍增；最终组合响应，不使用账本反推快照字段。

finance V6仅为`voucher_refund(shop_id,processed_time,id)`增加日查询索引；trade继续使用V1既有`idx_voucher_redemption_shop_status_time`，没有跨库SQL、共享Mapper或分布式事务。无日期时使用`Asia/Shanghai`当前自然日，非法日期稳定返回400；trade或merchant不可用时返回503而非不完整成功。提交`27c6d29`完成7组VM检查：认证/激活/非法日期、真实核销金额和次卡次数、多券退款主单金额不放大、双门店隔离、trade停机失败关闭与恢复、finance/trade实际OpenAPI、Gateway内部路径隔离、finance V6索引与跨库拒绝、夹具清零、旧trade/finance镜像回退时V6保留及当前恢复、只读根和唯一Gateway 18080端口。证据见`docs/verification/finance-merchant-today.json`；本子项标记“已实现”，阶段18因结算与导出未完成继续“开发中”。

## 2026-10-27 阶段18结算批次查询（已实现子项）

已本地实现原管理端和商户端结算列表/详情四条GET接口。管理员每次请求实时向identity校验`SETTLEMENT_MANAGE`；商户每次请求实时从merchant取得活动账号及权威`shopId`，列表不能由客户端选择门店，详情以`id + shop_id`共同过滤，跨店与不存在统一返回`SETTLEMENT_NOT_FOUND`。响应继续保留字符串ID、结算日期、状态、整数分金额、失败原因和处理时间七个字段，分页按`settlement_date DESC,id DESC`稳定排序。

## 2026-10-27 阶段18 T+1结算生成与首次Mock执行（已实现子项）

finance新增`financeSettlementGeneration` XXL-JOB，默认在`Asia/Shanghai`每日02:00以当天为结算日，锁定前一自然日闭开区间内尚未进入任何批次的合资格账本。金额方向保持单体规则，按门店写入唯一批次、不可变明细和固定渠道幂等键的首次尝试；V8新增`settlement_item(ledger_entry_id)`全局唯一约束，补齐既有“只在批次内唯一”可能导致并发重复结算的缺口。历史批次不会被重算或覆盖。

执行链路拆为短事务领取30秒租约、事务外Mock渠道调用和独立结果事务。只有当前未过期租约持有者能提交成功或失败，结果与`SettlementStatusChanged/SETTLEMENT_UPDATED` Outbox处于同一本地事务；默认Mock成功仍保持单体最终业务结果。失败批次保留给下一子项的显式重试，不在本阶段暗中重复出款。本地infrastructure 33项（7项环境跳过）、clients 41项、finance 102项通过。提交`0954537`完成11组VM检查：真实V8、02:00串行任务、前日账本和金额方向、重复生成、过期租约、Broker故障与原Outbox恢复、platform单次Inbox、夹具清零、V7镜像兼容V8、当前恢复、OpenAPI不变、只读根和唯一Gateway端口均通过。最终finance镜像为`sha256:88eebcbac1f55f6a27b3db8447b36ce71617bab365cddd36a255bcf576e2dd4f`，证据见`docs/verification/finance-settlement-generation.json`；本子项标记“已实现”，公开重试和导出继续待迁移。

## 2026-10-27 阶段18结算失败重试（已实现子项）

已本地迁移`POST /v1/admin/settlements/{id}/retry`。入口实时校验`SETTLEMENT_MANAGE`和8至128字符公开幂等键；短事务锁定批次，仅允许新键把`FAILED`批次恢复为`PROCESSING`并追加`WAITING`尝试，随后复用30秒租约和事务外Mock执行。相同键同批次在成功响应丢失后返回当前批次，不重复调用渠道；相同键跨批次、成功批次新键及处理中批次新键均返回稳定409。

数据库唯一键继续作为不同批次并发复用同一幂等键的最终栅栏；尝试先插入、批次后推进，唯一键竞争失败后使用`FOR UPDATE`当前读观察已提交赢家，避免可重复读旧快照，也不会遗留半推进状态。本地回归通过infrastructure 33项（7项环境跳过）、clients 41项和finance 110项；单体同步提交`8827309`修正相同幂等边界。首轮VM门禁真实复现旧快照问题并自动恢复上一健康镜像；提交`73eea70`修正后完成11组VM检查：权限与参数、失败重试、同键重放、三类409门禁、真实MySQL跨批次同键竞争、结算Outbox与platform Inbox、identity停机恢复、实际OpenAPI、V8与跨库拒绝、夹具清零、上一镜像回退及当前恢复、只读根和唯一Gateway端口均通过。最终镜像为`sha256:048d90b178a562513b9cefce1f48d36f262437e58acf6a403d5761fba18c20dd`，证据见`docs/verification/finance-settlement-retry.json`；本子项标记“已实现”，阶段18继续推进导出。

## 2026-10-27 阶段18 finance同步导出（已实现子项）

已本地实现单体通配导出中的finance自有资源：退款、资金账本和结算批次，以及`ledger-entries`、`ledger_entries`、`settlement`兼容别名。Gateway在原通配platform路由之前增加六条方法与字面路径精确匹配，其他资源继续进入原通配入口，避免finance跨库读取merchant、product、trade或platform事实。每个请求实时校验对应的`REFUND_MANAGE`、`COMMISSION_MANAGE`或`SETTLEMENT_MANAGE`权限；数据库只读取finance自有三张事实表，按ID稳定输出并以10001行探测单次10000行上限。

生成文件保持单体字段、中文列名、字符串ID、XLSX媒体类型、别名下载文件名和稳定错误码，并对`= + - @`开头文本增加公式注入保护。本地完整回归通过infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和finance 115项。提交`0ebee56`完成10组VM检查：三类权限、六条真实XLSX路由及别名、公式防护、未迁移资源归属、identity停机恢复、10001行真实数据拒绝、部署OpenAPI、V8与跨库拒绝、夹具清零、finance/Gateway旧版回退及当前恢复、只读根和唯一Gateway端口。finance与Gateway镜像分别为`sha256:5f71ecdaa51304126298d7780214e75d58252cb3b388e9821b9d2cc85e896365`和`sha256:489ecc1855a5a4bc29cadb36fd07b6ae54291204072b8d5cc5a2169de79177d7`，证据见`docs/verification/finance-export.json`；本finance子项标记“已实现”，其他服务资源导出仍未实现，阶段18继续“开发中”。

## 2026-10-27 阶段18 platform审计同步导出（已实现子项）

已本地实现`audits`、`audit-logs`和`audit_logs`三个单体兼容别名。Platform先识别资源，再实时向identity校验管理员会话并要求`AUDIT_READ`，未知资源在鉴权和数据库访问前返回`EXPORT_RESOURCE_INVALID`。导出只读platform自有`operation_audit_log`，字段顺序、中文列名、别名文件名、10000行上限和公式注入防护与单体契约保持一致；不读取identity或其他业务库。

新增4项Service测试和1项Controller测试均通过；platform 11项真实运行测试因本地未提供外部测试环境而按条件跳过，不计为成功证据。无新增依赖、Flyway或Gateway路由，原通配路径继续归platform，finance精确路由优先级不变。提交`5ddfda7`完成9组VM检查：认证与`AUDIT_READ`、三别名权威XLSX、公式防护、identity停机失败关闭与恢复、真实10001行拒绝、实际OpenAPI和内部路径隔离、platform V6、跨identity库1142拒绝、夹具清零、旧platform回退和当前恢复、只读根及唯一Gateway端口。当前镜像为`sha256:1b471f1eb0aa25bdbb83dcb63a0ddbbdb361f7b3e02284984c8dfdcd90eda87a`，证据见`docs/verification/platform-audit-export.json`；本子项标记“已实现”，阶段18因product/trade资源导出未迁移继续保持“开发中”。

## 2026-10-27 阶段18 merchant入驻申请同步导出（已实现子项）

已本地实现`merchant-applications`、`merchant_applications`和`applications`三个单体兼容别名。Gateway增加三条POST字面路径并在platform通配路由前按路径精确归merchant；其他资源归属不变。merchant先识别资源，再复用同请求已完成的管理员权威结果或实时向identity校验`MERCHANT_APPLICATION_REVIEW`，只读本库`merchant_application`七个单体字段，按ID稳定输出并以10001行探测单次10000行上限。输出保持别名文件名、中文列名、字符串ID、XLSX媒体类型、XML转义和公式注入防护。

无新增依赖、Flyway、跨库SQL、共享Mapper或Entity。完整回归通过infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和merchant 156项，零失败。提交`1845289`完成10组VM检查：认证和`MERCHANT_APPLICATION_REVIEW`、三别名权威XLSX、公式防护、未迁移订单仍归platform、identity停机失败关闭与恢复、真实10001行拒绝、实际OpenAPI和内部路径隔离、merchant V4、跨identity库1142拒绝、夹具清零、merchant/Gateway旧版回退及当前恢复、只读根和唯一Gateway端口。当前merchant/Gateway镜像分别为`sha256:b94657b3e92558cc1f3158c25d3cb2ea4b31c3bd795c862c492e138717dee5bb`和`sha256:80bc59a95c3b53815913ec63ff88580dc6b349b9a76d0ba0622fa9b9220ce5ee`，证据见`docs/verification/merchant-application-export.json`；本子项标记“已实现”，阶段18继续迁移product/trade导出。

## 2026-10-27 阶段18 product商品同步导出（已实现子项）

已完成`vouchers`、`voucher-products`和`voucher_products`三个单体兼容别名的本地实现。Gateway在platform通配路由前增加三条POST字面精确路由；product先拒绝未知资源，再通过identity权威会话校验`VOUCHER_REVIEW`。导出只读product自有`voucher_product`的10个单体字段，按ID升序最多读取10001行，用额外一行判定单次10000行上限。列顺序、字符串ID、别名文件名、XLSX媒体类型、XML转义、公式注入防护和错误码与单体一致。

本切片不新增依赖、Flyway、表、列、索引、跨库SQL、共享Mapper或Entity。定向测试中Gateway 5项、product导出4项通过；完整回归中infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和product 110项通过，零失败。提交`d09043c`完成10组VM检查：`VOUCHER_REVIEW`权限、三别名真实XLSX、公式防护、platform通配兜底、identity停机失败关闭与恢复、10001行真实数据拒绝、实际OpenAPI和内部路径隔离、product V2及跨identity库1142拒绝、夹具清零、product/Gateway旧版回退与当前恢复、只读根和唯一Gateway端口均通过。product/Gateway镜像分别为`sha256:2929828a812c6baf8f252fe111f0e3776b8e19a48924fdd573786f62a680015b`和`sha256:0c2a82b3d6aed0e428f3d4b0340fe40dedece501cb88bebfd0653d5a239279c3`，证据见`docs/verification/product-export.json`；本子项标记“已实现”，阶段18仅剩trade资源导出。

## 2026-10-27 阶段18 trade订单与核销同步导出（已实现子项）

已实现`orders`与`redemptions`两类单体兼容同步XLSX。Gateway以两条POST字面精确路由覆盖platform通配路由；trade先识别资源，再使用独立`identity.admin.verify`服务身份实时校验`TRADE_READ`。查询只读trade自有`voucher_order`和`voucher_redemption`，按ID升序读取10001行判断10000行上限；字段、中文列名、字符串ID、文件名、媒体类型、错误码、XML转义和公式注入防护保持单体一致。

本切片不新增依赖、Flyway、表、列、索引、跨库SQL、共享Mapper或Entity。定向测试为Gateway 5项、trade 9项；完整回归为infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和trade 114项，零失败。首轮VM门禁因验收脚本错误地用未导出的商品标题检查核销公式防护而自动回退并清理夹具；提交`962b128`修正为实际导出的撤销原因后完成10组检查：`TRADE_READ`、两类权威XLSX、platform通配兜底、identity停机恢复、真实10001行拒绝、实际OpenAPI/Knife4j、trade V5、跨identity库1142拒绝、夹具清零、identity/trade/Gateway旧版回退与当前恢复、只读根及唯一Gateway端口。trade/Gateway镜像分别为`sha256:0ba040919fbd5cf77463e057da1768a1ce9b8a20a76b8d91ba39b131fe2bac39`和`sha256:51ceda52b679f73faed191fd447cf738db9d95b0d6c41fd76d054d89e988a289`，证据见`docs/verification/trade-export.json`；本子项标记“已实现”；V9绝对租约专项已通过，阶段18整体仍保持“开发中”，真实渠道、强杀、断电、多实例、TLS及阶段21未完成。

本切片只读finance自有`settlement_batch`，不读trade、merchant业务库，不共享Entity，也不修改结算事实。finance V7增加`idx_settlement_batch_date_id(settlement_date,id)`供管理员全量倒序分页；商户列表继续复用`uk_settlement_batch_shop_date`。路径ID保持`INVALID_ID`，分页边界在入口确定性校验，避免仅依赖方法代理。本地完整回归通过infrastructure 33项（7项环境跳过）、clients 41项和finance 92项，聚合打包通过。

首次VM门禁的2039后时间夹具被MySQL `TIMESTAMP`上限拒绝，工具在首条结算事实落库前清理并恢复旧镜像；改用2037后业务检查通过。第二次复跑因“当前版本”已是首次验收成功版本而误选回退基线，工具恢复该健康镜像；现明确区分失败恢复版本和V6兼容基线。最终提交`757a6bc`完成9组检查：认证、`SETTLEMENT_MANAGE`、账号激活、参数边界、管理员稳定分页和七字段详情、商户门店隔离与跨店隐藏、identity/merchant停机恢复、实际OpenAPI、V7、跨库拒绝、业务事实零写入、夹具清零、V6旧镜像回退时V7保留、当前恢复、只读根和唯一Gateway端口。finance镜像为`sha256:80725353b5c1bb98a0527d0900181f3261235e5f01c95dc4df761853a34a2de1`，证据见`docs/verification/finance-settlement-query.json`。本查询子项标记“已实现”；结算生成、执行重试和导出仍未实现。

## 2026-10-28 阶段19消费者工单关闭与重开（已实现子项）

已本地迁移`POST /v1/users/me/customer-service/tickets/{id}/closure`与`POST /v1/users/me/customer-service/tickets/{id}/reopening`。关闭在support本地短事务中锁定本人申请工单，仅允许`OPEN`、三类等待和`RESOLVED`进入`CLOSED`，清空等待字段并建立七天重开窗口；`CLAIMED`等非法迁移保持单体409错误。重开只接受`RESOLVED`或仍在期限内的`CLOSED`，按是否存在受理人恢复为`OPEN`或`CLAIMED`，清理解决、关闭、重开和等待时间并重置四小时SLA。

两个命令均使用行锁和既有`version`条件更新，不跨服务事务、不新增DDL。完整聚合测试通过infrastructure 33项（7项环境跳过）、clients 41项和support 19项，共93项零失败。部署`69d4630`完成14组VM检查：关闭白名单、七天窗口、按受理人重开、已解决无受理人重开、过期拒绝、重复命令409、归属隐藏、同实例双请求并发单赢家、identity停机恢复、实际OpenAPI/Knife4j、V1/V2、跨库拒绝、夹具清理、上一版本回滚、当前恢复、只读根和唯一Gateway端口均通过。第一次验收因`CLAIMED`夹具缺少受理人而按业务规则正确返回`OPEN`，工具自动回滚并清理；补齐真实受理事实后完整复验通过。证据见`docs/verification/support-consumer-lifecycle.json`，镜像为`sha256:e73d7fa9cb69af59af86cce540130bb8b161cea25c026a047f7ed7c10da2c8f8`；本子项标记“已实现”，多实例竞争、进程强杀、断电和TLS未验证。

## 2026-10-28 阶段19消费者公开回复（已实现子项）

已本地迁移`POST /v1/users/me/customer-service/tickets/{id}/messages`。support在单一本地事务中锁定本人申请工单、校验状态、写入`PUBLIC`消息、原子绑定当前消费者在同工单上传且未过期的临时附件，并推进工单最后消息时间、等待字段和版本。`WAITING_CUSTOMER`与`RESOLVED`仅在已有受理人时唤醒为`CLAIMED`；`OPEN/CLAIMED`保持状态，关闭或其他等待状态按单体错误拒绝。消息类型、内容去空格、最多9个附件、重复ID和绑定冲突语义保持不变。

本切片不新增DDL、不调用其他业务服务、不实现附件上传或对象读取。完整回归通过infrastructure 33项（7项环境跳过）、clients 41项和support 22项，共96项零失败。部署`552f94d`完成17组VM检查：真实回复与附件绑定、等待状态唤醒、附件链中第二项冲突时消息/首个附件/工单版本整单回滚、重复附件/非法类型/空正文/关闭/未认领/越权门禁、同实例双请求回复不丢消息与版本、identity停机恢复、实际OpenAPI/Knife4j、V1/V2、跨库拒绝、夹具清理、上一版本回滚、当前恢复、只读根和唯一Gateway端口均通过。首次部署的业务检查已通过，回滚阶段因工具仍按更早“仅消息游标”版本断言而误报，服务恢复上一健康镜像；更新为生命周期基线后完整复验通过。证据见`docs/verification/support-consumer-reply.json`，镜像为`sha256:e26398ca9b0c67a090a4f1c3ecad09a1b576078af99db933339a8b11704ca75d`；本子项标记“已实现”。

## 2026-10-28 阶段19消费者工单创建（已实现子项）

已本地迁移`POST /v1/users/me/customer-service/tickets`及两个最小内部上下文查询。trade以`trade.support-context.read`独立scope校验订单、用户券和核销记录的消费者归属，只返回各自订单ID；finance以`finance.support-context.read`独立scope校验退款归属，只返回退款订单ID。support不接收跨服务Entity，不读取交易或资金数据库，在本地比较同一订单链路后才开启support单库短事务写工单、可选首条消息和附件绑定。签名正文、nonce、防外部Bearer、调用方隔离、字符串ID、类型、SLA、首条消息与附件规则保持现有契约。

本切片无新增DDL、依赖或跨库事务。完整聚合回归通过infrastructure 33项（7项环境跳过）、clients 43项、trade 117项、finance 119项和support 30项，共342项零失败，聚合编译成功。提交`0c08961`部署后完成26组VM检查：既有消费者查询/消息/生命周期/回复回归、真实同订单链路创建、首条公开消息、空描述、类型与字符串ID校验、订单/券/核销/退款归属隐藏、链路冲突、重复与无消息附件拒绝、附件绑定冲突整单回滚、trade和finance分别停机失败关闭与恢复、无关联GENERAL工单不依赖交易服务、两个internal路径网关拒绝、实际三服务OpenAPI、support V1/V2、跨trade/finance库1142拒绝、夹具清理、三服务旧版回滚和当前恢复、只读根及唯一Gateway端口。证据见`docs/verification/support-consumer-create.json`、`docs/verification/support-deployment.json`和`docs/openapi/support-deployed.json`；公开创建与两个内部权威能力标记“已实现”，阶段19因其余客服端和附件/SLA尚未迁移而继续“开发中”。

## 2026-10-28 阶段19商户工单列表与详情（已实现）

已本地迁移`GET /v1/merchant/customer-service/tickets`和`GET /v1/merchant/customer-service/tickets/{id}`。support通过独立merchant会话配置向`/internal/v1/merchants/session`转发唯一外部Bearer，只接受`ACTIVE`且绑定有效营业门店的权威摘要；merchant摘要新增账号停用来源和门店状态，区分账号停用、门店停用与绑定门店缺失，并以兼容构造器保持既有内部调用源码兼容。数据查询只允许`applicant_type=MERCHANT AND applicant_id=当前商户账号ID`，同店其他员工不能共享工单。列表保持最后消息时间和ID倒序且不内嵌消息，详情只返回最新20条公开消息、已绑定附件与商户端内容路径，内部备注不外泄；分页偏移改用long计算，极大合法页码不再发生int溢出。

本切片不新增DDL或依赖。infrastructure 33项（7项环境跳过）、clients 43项、merchant 157项和support 39项通过，合计272项零失败，相关模块编译成功。提交`98039c5`部署后完成27组VM检查：既有消费者全回归、独立`merchant.session.verify`身份、真实Gateway和MySQL、商户账号与同店员工隔离、极大页码、公开消息与商户附件路径、内部备注和临时附件隐藏、未登录/未激活/账号停用/门店停用/门店缺失、merchant停机503与恢复、实际OpenAPI、support V2与merchant V4、support账号跨merchant库1142拒绝、夹具清理、两个服务旧版回滚和当前恢复、只读根及唯一Gateway端口均通过。首次VM构建因根盘已满在更新服务前中止，只清理未使用的Docker构建缓存后重试；首次业务门禁按现有`INVALID_ID`契约修正测试断言并自动回滚，未修改业务代码或数据。验收后仅定向删除无容器引用的失败SHA `534c3b4`两个镜像标签及313MB发布目录，未删除当前/回滚镜像或任何数据卷；根盘剩余约820MB，容量扩展仍是后续部署前风险。证据见`docs/verification/support-merchant-read.json`、`docs/verification/support-deployment.json`、`docs/verification/merchant-deployment.json`和两个部署OpenAPI；两个公开接口标记“已实现”，阶段19因其余商户命令、管理端、附件与SLA尚未迁移而继续“开发中”。

## 2026-10-28 阶段19商户创建、消息游标与公开回复（已实现）

本地已迁移`POST /v1/merchant/customer-service/tickets`及工单消息GET/POST。support先使用merchant权威会话取得商户账号ID和门店ID，再以原有两个最小权限服务身份分别调用trade和finance新增的商户上下文接口；trade只按门店返回订单、券、核销各自对应订单ID，finance只按门店返回退款对应订单ID，support在事务外比较同一订单链路后才进入本地事务。工单、首条公开消息、零至九个商户临时附件绑定只写support自有表；消息游标以`MERCHANT + merchantAccountId`独立推进，回复只在`OPEN/CLAIMED`或已受理的`WAITING_MERCHANT/RESOLVED`状态下提交，同店其他账号不可见也不可回复。

本切片不新增DDL、依赖、跨库SQL或分布式事务。infrastructure 33项（7项环境跳过）、clients 43项、trade 118项、finance 120项和support 45项通过，合计359项零失败，相关模块编译成功。首轮VM门禁发现旧消费者回归仍要求旧OpenAPI全集，修正后继续精确覆盖新增路由；真实链路随后发现Feign发送端和trade/finance接收端各自只允许消费者路径，两个失败版本均在写入客服事实前安全返回500/503并自动恢复上一已验证镜像。固定白名单补入商户路径并增加三组签名/过滤器测试后，提交`39a67d8`完成37项VM检查：消费者与商户只读回归、门店归属、同订单链、跨店隐藏、账号级消息游标、等待商户唤醒、附件冲突整单回滚、trade/finance停机失败关闭与恢复、GENERAL无依赖创建、三个公开和两个内部OpenAPI、Gateway内部路径拒绝、support V2/trade V5/finance V8、跨库1142拒绝、夹具清理、三服务旧版回滚和当前恢复、只读根及唯一Gateway 18080端口。当前三服务运行同一SHA镜像；证据见`docs/verification/support-merchant-commands.json`及三个部署证据，三个公开接口和两个内部权威能力标记“已实现”，阶段19仍因附件命令、管理工作台、标签转交与SLA任务未完成而保持“开发中”。

## 2026-10-28 阶段19客服附件platform私有对象前置（已实现子项）

platform新增仅供`roamly-support`使用的三个精确内部POST能力：保存、读取和删除客服私有图片。调用使用独立`platform.media.support`范围、Ed25519正文签名、Nonce防重放和固定幂等键策略；外部Bearer与Seata上下文均不得传播。图片继续执行单体10MB、JPEG/PNG/WebP、扩展名/MIME/签名一致及320至8192像素规则，私有对象键固定为`customer-service/{ticketId}/{attachmentId}.{ext}`。support仍独占附件业务元数据，platform只操作对象字节，不复制工单、上传者或绑定状态。

本切片不新增Flyway、公开接口或support数据库写入。聚焦6项通过；完整回归通过infrastructure 33项（7项环境跳过）、clients 45项和platform 89项（19项外部环境跳过），零失败。提交`f92df08`完成9组VM检查：独立support媒体身份与scope、确定性上传重放、私有内容逐字节往返、真实SeaweedFS对象、非法图片与缺失幂等键、存储停机503及恢复、幂等删除与对象消失、运行OpenAPI和Gateway内部隔离。随后回退到`5ddfda7`旧platform确认能力不存在，再恢复`f92df08`并完整复验，唯一主机发布端口仍为Gateway 18080。证据见`docs/verification/support-media-object.json`和`platform-deployment.json`；本platform前置子项标记“已实现”，消费者与商户公开附件接口仍为“未实现”。进程强杀、断电、TLS和support端到端事务尚未验证。

## 2026-10-28 阶段19消费者与商户客服附件（已实现子项）

本地已迁移消费者和商户共六个公开附件接口。support先按当前登录域重新校验工单归属，再调用platform受限私有对象能力；上传成功后只在support写入24小时`TEMPORARY`元数据，元数据失败会用原附件ID补偿删除对象。读取会重新校验工单、临时上传者和绑定消息`PUBLIC`可见性；删除只允许本人上传且尚未绑定的临时附件，support先推进`DELETED`，对象删除失败仅记录受限告警并留给后续清理，不回滚已提交业务状态。

本切片不新增DDL、跨库SQL或分布式事务；对象调用位于support本地数据库事务之外。multipart限制固定10MB，公开内容响应保持`no-store`和UTF-8内联文件名，platform格式错误和存储不可用映射为稳定400/413/503。对象快照异常时只对符合本次工单与附件ID确定性白名单的对象键执行补偿，拒绝删除非预期路径。新增8项聚焦测试；完整回归通过infrastructure 33项（7项外部环境跳过）、clients 45项和support 53项，聚合编译成功。当前仅标记“本地已实现、VM待验收”，真实Gateway、SeaweedFS、运行OpenAPI、故障恢复、跨版本回退和夹具清理完成前不得改为“已实现”。

首次VM诊断发现JVM与MySQL对`TIMESTAMP`的时区解释使24小时临时期限变为32小时，权限和对象字段均正确。实现已改为在同一条support插入SQL中使用数据库`CURRENT_TIMESTAMP + INTERVAL 24 HOUR`，删除时间同样由数据库生成，避免跨进程时区换算改变业务期限；该缺陷不会通过放宽验收规避，修复后需重新执行本地与VM回归。

提交`b796a93`完成11组VM检查：消费者与商户真实图片上传、24小时临时元数据、逐字节下载及`no-store`/内联响应头、不同消费者隔离、公开绑定可读且不可删、临时删除、商户内部消息附件隐藏、非法图片零元数据、platform停机503与恢复、support V2和跨merchant库1142拒绝、实际六路径OpenAPI、上一support版本回退、当前恢复及恢复后完整复验、只读根、受限日志和唯一Gateway 18080端口均通过。证据见`docs/verification/support-attachments.json`、`support-deployment.json`和实际OpenAPI；本子项标记“已实现”。VM未注入数据库写入失败，元数据失败后的对象补偿由本地测试覆盖；进程强杀、断电、多实例和TLS未验证。

## 2026-10-28 阶段19管理端客服只读工作台（已实现子项）

本地已迁移管理端工单队列、工单详情和消息游标三个GET接口。support使用独立管理员验证配置调用identity的`/internal/v1/admins/session`，每次按`CUSTOMER_SERVICE_READ`实时确认会话、账号状态、改密门禁和权限；队列固定保留六种单体筛选、状态/申请人/标签组合条件及SLA与优先级排序。详情和消息向管理员展示公开、内部与系统消息，附件生成管理端内容路径；非空消息页只单调推进当前管理员独立已读游标。

本切片不新增Flyway、业务依赖、跨库SQL或分布式事务，也不包含认领、回复、状态、转交、标签、快捷回复和管理端附件命令。新增8项授权与查询测试后，完整回归通过infrastructure 33项（7项环境跳过）、clients 45项和support 61项，共139项零失败，聚合编译成功。

提交`c07fbbf`完成12组VM检查：真实管理员登录与`CUSTOMER_SERVICE_READ`拒绝、六类队列、SLA/优先级排序、组合筛选、内部消息、管理端附件路径、游标单调性、业务事实只读、identity停机503与恢复、实际OpenAPI/Knife4j、Gateway内部隔离、support V2、跨库1142拒绝、夹具清理、上一identity/support版本回退、当前恢复和恢复后复验、容器只读根及唯一Gateway 18080端口全部通过。独立`support-identity-admin-v1`只拥有`identity.admin.verify`，私钥仅保存在VM受限环境文件。证据见`docs/verification/support-admin-query.json`、两个服务部署证据和实际OpenAPI；三个管理端只读接口标记“已实现”，阶段19仍因管理写操作、管理端附件、标签快捷回复与SLA任务未完成而保持“开发中”。

## 2026-10-29 阶段19管理端认领、回复、内部备注与附件（已实现子项）

本地已迁移管理端认领、公开回复和内部备注三个写命令，并补齐管理端附件上传、读取和临时删除。每个写命令按`CUSTOMER_SERVICE_MANAGE`向identity实时授权；附件沿用单体`CUSTOMER_SERVICE_READ`语义。认领使用`OPEN + assignee IS NULL`条件更新保证并发只有一个胜者；公开回复只允许`CLAIMED -> WAITING_CUSTOMER/WAITING_MERCHANT`，内部备注只更新消息、备注标志和版本。非当前受理人禁止回复，`PLATFORM_ADMIN`保留单体超级管理员代理权限。

修复了不适合微服务的同步审计复制方案：工单、消息、附件绑定、版本和`OperationAuditRecorded` Outbox在support本地事务同成同败；提交后投递器以原eventId调用platform幂等审计入口，platform失败时保留事件重试，不回滚或重复客服事实。platform仅为`roamly-support + platform.audit.support`接受认领、公开回复、内部备注和人工状态变更四个白名单动作，不放宽identity、merchant或product审计边界。

本地已通过infrastructure 33项（7项环境跳过）、clients 45项、platform 90项（19项环境跳过）和support 77项，共245项零失败，聚合编译成功。VM最终以提交`42e2c55`完成14组检查：管理权限与错误契约、并发认领单赢家、消费者/商户公开回复、内部备注状态保持、管理端真实附件、受理人和平台管理员代理规则、附件冲突导致消息/绑定/版本/Outbox整单回滚、support Outbox到platform审计恰好一次、platform停机期间业务成功与原eventId恢复、六条运行OpenAPI、support V2/platform V6、双向跨库1142拒绝、夹具清零、旧版回滚、当前恢复及恢复后完整复验。容器保持只读根且仅Gateway发布18080，证据见`docs/verification/support-admin-commands.json`。本子项标记“已实现”；阶段19因转交、标签、快捷回复和SLA任务仍未完成而继续“开发中”。

## 2026-10-29 阶段19客服人工状态迁移（已实现子项）

新增单体兼容的`PUT /v1/admin/customer-service/tickets/{id}/status`，仅允许`OPEN -> CLAIMED/CLOSED`、`CLAIMED -> WAITING_CUSTOMER/WAITING_MERCHANT/WAITING_INTERNAL/RESOLVED`、三种等待状态返回`CLAIMED`或进入`CLOSED`、`RESOLVED -> CLOSED/CLAIMED`；`CLOSED`不允许管理端再迁移。非`OPEN`工单仍限当前受理人操作，`PLATFORM_ADMIN`保留代理权限。工单行锁、版本条件更新、等待/解决/关闭时间事实、内部系统消息与`OperationAuditRecorded` Outbox在support本地事务中同成同败，platform审计白名单只额外开放`CUSTOMER_SERVICE_STATUS_CHANGED`。

同步修正单体的聚合不变式缺陷：原`OPEN -> CLAIMED`仅改状态而未设置受理人，现在单体和微服务都在同一工单锁内自动绑定当前管理员，不改其他状态机、权限或错误码。单体提交`8f0da74`的客服10项测试通过；微服务定向support 13项和platform白名单1项通过，聚合回归通过infrastructure 33项（7跳过）、clients 45项、platform 90项（19跳过）和support 81项，共249项零失败。本切片不新增Flyway。

提交`570c50c`构建的support/platform镜像完成16项VM检查：未知枚举400、权限拒绝、五条合法迁移、关闭后非法迁移、非受理人拒绝、`OPEN -> CLAIMED`原子绑定、等待/解决/关闭时间事实、版本和五条系统消息、失败命令零Outbox、support Outbox到platform审计、platform停机保留原eventId并恢复、七条管理命令OpenAPI、support V2/platform V6、双向跨库1142拒绝、夹具清零、旧版回退和当前恢复。首次部署因support生产端审计白名单遗漏新动作而返回500，业务与Outbox由同一本地事务完整回滚，脚本恢复旧镜像；补齐白名单并保留未迁移转交动作拒绝测试后完整复验通过。当前两服务运行`570c50c`镜像，只读根保持且仅Gateway发布18080；证据见`docs/verification/support-admin-commands.json`。本子项标记“已实现”，进程强杀、断电、多实例竞争和TLS仍未验证。

## 2026-10-29 阶段19客服工单转交（已实现）

新增单体兼容的`POST /v1/admin/customer-service/tickets/{id}/transfer`和`GET /v1/admin/customer-service/tickets/{id}/transfers`。写命令先实时要求`CUSTOMER_SERVICE_MANAGE`，再以support既有`identity.admin.verify`服务身份调用管理员按ID权威接口；只有当前启用的`CUSTOMER_SERVICE`或`PLATFORM_ADMIN`可以成为目标，停用、不存在和角色不符统一保持`INVALID_TRANSFER_TARGET`。目标校验不转发外部Bearer，并在support数据库事务开始前完成，identity不可用时返回503且不锁定工单。

本地事务锁定工单后只允许当前受理人操作，`PLATFORM_ADMIN`保留代理治理权限；未认领、相同受理人、`RESOLVED/CLOSED`和非法状态保持单体错误。成功后工单归一为`CLAIMED`并清空消费者/商户等待时间，同时只追加`customer_service_transfer`原受理人、目标受理人、操作人和去空格原因，追加内部系统消息及`CUSTOMER_SERVICE_TICKET_TRANSFERRED`审计Outbox。platform只为support既有审计scope增加该动作，标签动作仍被拒绝。转交历史实时要求`CUSTOMER_SERVICE_READ`，只读support自有表并按创建时间和ID正序返回。本切片不新增Flyway、服务身份scope、跨库SQL或分布式事务；聚焦support 11项和platform 1项通过，完整回归通过infrastructure 33项（7跳过）、clients 45项、platform 90项（19跳过）和support 90项，共258项零失败。

提交`1ee549c`构建的support/platform镜像完成19项VM检查：转交权限、目标管理员启用状态和角色、非法ID、当前受理人及平台管理员代理、未认领/相同受理人/已解决拒绝、等待状态归一、历史顺序、版本与系统消息、失败零写入、identity停机时事务前503及恢复、原eventId审计落platform、运行OpenAPI、support V2/platform V6、双向跨库1142拒绝、夹具清零、旧版接口不存在及当前版本恢复后复验。首轮部署因新增转交夹具插入旧固定索引中导致既有“未认领回复”工具断言误取行，脚本自动恢复旧镜像；修正夹具顺序和数量断言后业务代码无需变更即通过。当前两服务运行`1ee549c`镜像，只读根保持且仅Gateway发布18080；证据见`docs/verification/support-admin-commands.json`。本子项标记“已实现”，进程强杀、断电、多实例竞争和TLS仍未验证。

## 2026-10-29 阶段19客服工单标签（已实现）

新增单体兼容的`GET /v1/admin/customer-service/tags`和`PUT /v1/admin/customer-service/tickets/{id}/tags`。标签字典每次实时要求`CUSTOMER_SERVICE_READ`并只返回启用项；完整替换实时要求`CUSTOMER_SERVICE_MANAGE`，保持最多10个正整数字符串ID、拒绝重复、拒绝不存在或停用标签、空集合清空全部关系的契约。请求ID顺序被保存在新关系中并由工单详情按关系ID返回。

写操作先锁定support自有工单，再完整验证标签集合，随后删除旧关系、按请求顺序插入`customer_service_ticket_tag`并写`CUSTOMER_SERVICE_TAGS_REPLACED`审计Outbox，全部处于同一本地事务。标签变化沿用单体语义，不修改工单主状态、时间和`version`，不新增系统消息；platform仅增加该精确审计动作，快捷回复动作仍拒绝。本切片不新增Flyway、服务身份scope、远程调用、跨库SQL或分布式事务。聚焦support 8项、platform 1项通过；完整回归通过infrastructure 33项（7跳过）、clients 45项、platform 90项（19跳过）和support 96项，共264项零失败。

提交`8bc9bb2`构建的support/platform镜像完成21项VM检查：字典读写权限、启用项过滤、重复/非法/缺失/停用/超限标签、失败命令保留旧关系且零Outbox、请求顺序、空集合清理、同工单并发替换无混合集合、创建管理员、状态与版本不变、原eventId审计落platform、11条管理命令OpenAPI、support V2/platform V6、双向跨库1142拒绝、标签及全部业务夹具清零、旧版标签路由不存在和当前恢复后复验。首次部署的业务门禁已通过，回滚阶段因工具仍把上一阶段已有转交路由列为本次禁用路由而误报并自动恢复旧镜像；收窄为两个标签路由后完整通过。当前两服务运行`8bc9bb2`镜像，只读根保持且仅Gateway发布18080；证据见`docs/verification/support-admin-commands.json`。本子项标记“已实现”，进程强杀、断电、多实例调度竞争和TLS仍未验证。

## 2026-10-29 阶段19客服快捷回复（已实现）

新增单体兼容的`GET/POST /v1/admin/customer-service/quick-replies`与`DELETE /v1/admin/customer-service/quick-replies/{id}`。列表实时要求`CUSTOMER_SERVICE_READ`，只返回全部启用团队模板和当前管理员本人启用的个人模板，并按`sort_order,id`正序；创建和删除实时要求`CUSTOMER_SERVICE_MANAGE`。普通客服只能创建和删除自己的个人模板，只有平台管理员可以创建和删除团队模板；标题、内容、范围和默认排序值保持单体契约，删除继续采用软停用。

创建事务写入support自有`customer_service_quick_reply`并追加`CUSTOMER_SERVICE_QUICK_REPLY_CREATED` Outbox；删除先锁定模板并完成所有者或平台角色校验，再软停用并追加`CUSTOMER_SERVICE_QUICK_REPLY_DELETED` Outbox。platform仅对`CUSTOMER_SERVICE_QUICK_REPLY`对象开放这两个精确动作，审计原因保留`PERSONAL/TEAM`范围，未放宽工单审计动作。本切片不新增Flyway、服务身份scope、远程调用、跨库SQL或分布式事务。

聚焦support 10项、platform 2项通过；完整聚合回归通过infrastructure 33项（7跳过）、clients 45项、platform 91项（19跳过）和support 104项，共273项零失败。首轮VM门禁确认快捷回复业务事实成功，但共享`AuditAppendCommand`仍拒绝新对象类型，使Outbox保持未确认；工具自动恢复上一健康镜像。提交`5df34e2`精确补齐共享对象枚举后完成24项VM检查：读写权限、个人可见性、团队角色、去空格、默认/显式排序、所有者、软删除、失败零副作用、创建/删除及范围审计、platform停机恢复、14条管理端OpenAPI、support V2/platform V6、双向跨库1142拒绝、快捷回复及全部夹具清零、旧版三个路由不存在、当前版本恢复和恢复后完整复验。当前support/platform均运行`5df34e2`镜像，只读根保持且仅Gateway发布18080；证据见`docs/verification/support-admin-commands.json`。本子项标记“已实现”，进程强杀、断电、多实例调度竞争和TLS仍未验证。

## 2026-10-29 阶段19客服SLA与空闲关闭（已实现，阶段19完成）

support新增两个仅在部署显式启用时注册的XXL-JOB处理器：`supportSlaRefresh`负责把截止时间已过、尚未标记且状态不是`RESOLVED/CLOSED`的工单标记为SLA超时；`supportIdleClose`负责关闭`RESOLVED/WAITING_CUSTOMER/WAITING_MERCHANT`中最后消息时间或更新时间已满七天的工单，并以数据库当前时间建立新的七天重开窗口。两项规则逐项复用单体条件，均为support自有库单条更新，不读取其他服务、不修改消息或审计事实，也不建立本地`@Scheduled`线程。

任务入口统一接入既有XXL-JOB 3.4.2与OpenTelemetry根Span；配置默认关闭，启用时必须提供调度中心地址、访问令牌、执行器名称、内网端口和日志目录。新增服务、配置和运行时契约测试后，`mvn -pl roamly-support -am test`通过infrastructure 33项（7项环境跳过）、clients 45项和support 109项，共187项零失败；依赖树确认`xxl-job-core 3.4.2`和可选`lombok 1.18.46`。本切片不新增Flyway、公开接口、服务身份或跨库事务。

VM以`8178abb`镜像完成12项最终门禁：唯一内网执行器、分钟/小时串行任务、SLA状态选择、两种空闲时钟、七天重开窗口、版本单次推进、重复执行无副作用、执行器停机500及恢复后真实200补做、两任务保持激活、support V2和跨identity库1142拒绝、35项客服HTTP操作与单体集合完全一致、旧镜像无执行器、当前恢复后完整复验、夹具清零、只读根与唯一Gateway 18080。前三次执行分别暴露过近触发、验证连接时区和心跳时间断言问题，均在失败后暂停任务、清理夹具并自动恢复旧镜像；未修改业务规则或放宽门禁。证据见`docs/verification/support-sla.json`和`support-deployment.json`。阶段19至此标记“已实现”；MySQL故障、进程强杀、断电、多实例调度竞争和TLS仍留作阶段20/22韧性验收。

## 2026-10-29 阶段20 support审计调度统一（已实现子项）

support审计继续使用既有本地事务Outbox、原eventId、租约和platform幂等入口，只把无人值守唤醒从进程内固定延迟改为既有support XXL-JOB执行器的`supportAuditDelivery`。任务固定每5秒、首节点、串行、60秒超时和两次失败重试，单轮最多领取20条；出现首条保留事件即停止本批并向调度中心报告失败。只有`ray.audit.transport=http-outbox`且`ray.job.enabled=true`时注册任务，启用执行器后原本地`@Scheduled`回退自动关闭，避免双调度源。

本地`mvn -pl roamly-support -am test`通过infrastructure 33项（7项环境跳过）、clients 45项和support 112项，共190项零失败。本切片不改变公开接口、审计载荷、Flyway、数据库表、服务身份、业务状态或错误码。

VM以`36c68d5`构建镜像并完成10组检查：5秒串行任务定义、support V2和跨platform库1142拒绝、停用任务时事件保持`PENDING/attempts=0`、启用后确认且platform只落一条、platform停机时任务失败并保留原事件、恢复后同eventId确认、35项客服HTTP操作不变、上一镜像拒绝新处理器、当前镜像恢复后复验、夹具清零、只读根和唯一Gateway 18080均通过。镜像为`sha256:ac98fc134a1f546b8bc4156179f026871fd17cdc5d771b992f9d4e38a835a8bd`，证据见`docs/verification/support-audit-job.json`。本子项标记“已实现”；阶段20整体仍有其他任务与观测收口工作。

## 2026-10-29 阶段20 product审计调度统一（已实现子项）

product新增独立内网XXL-JOB执行器和`productAuditDelivery`处理器，固定每5秒、首节点、串行、60秒超时和两次失败重试。审计仍使用原RocketMQ生产者、Outbox租约、eventId、Topic与ACL；单轮最多处理20条并保持既有“某条保留后继续同批其他事件”的语义，只要本批存在保留事件就向调度中心报告失败。启用执行器时原本地`@Scheduled`轮询自动关闭，默认未启用时保留开发兼容路径。

本地`mvn -pl roamly-product -am test`通过infrastructure 33项（7项环境跳过）、clients 45项和product 116项，共194项零失败；配置固定product内网端口9993并在监听前校验调度地址、共享令牌、端口和日志目录。本切片不改变公开接口、商品业务规则、审计载荷、Flyway或数据库事实。

VM以`ec735cb`构建镜像并完成18组检查：执行器与5秒串行计划、停用任务零领取、真实商品和审计Outbox、成功与Broker中断失败任务日志、原事件恢复、platform Inbox去重、公开鉴权/校验/四券型默认值、platform隔离、OpenAPI和内部路由、product V2、三服务夹具清零、HTTP表面不变、上一镜像任务失败、当前镜像恢复后完整复验、只读根与唯一Gateway 18080均通过。首次门禁仅因product旧Compose引用已清理的platform镜像而无法恢复故障注入，工具改为合并platform权威发布清单后业务代码原样通过。镜像为`sha256:a1164fa899b49766c0ebf9e816461063ec4bb43a4eaff744a356836a4ba2294c`，证据见`docs/verification/product-audit-job.json`。本子项标记“已实现”。
