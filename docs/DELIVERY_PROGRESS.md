# 实施进度与Git提交总结

2026-11-17微服务测试版最终交付门禁通过：214/214公开操作和安全声明一致，零个无法解释的业务差异；Maven 18/18模块共1382项测试零失败零错误，Python 197项零失败且全部脚本语法通过，依赖树成功并记录BOM调解及唯一上游Javassist POM警告。九服务真实空库Flyway迁移、完整表集、当前版本和跨库拒绝通过，临时库/账号全部删除。最终数据库、接口与运维门禁绑定当前已验证代码SHA，VM保持24容器就绪、仅Gateway 18080公开、根盘82%。阶段2–4、6–8、10、13、17–18、20–22在本期单VM测试版口径内全部“已实现”；生产化后续仅包括TLS/mTLS、多实例、多Broker、异机加密灾备、真实金融渠道及在线切换。用户未提交的`deploy_product_delete.py`修改因移除商品媒体写身份的显式注入、使部署依赖远端旧状态，已保留但从所有交付提交和验证源中排除。权威证据见`verification/final-delivery.json`。

2026-11-17阶段22最终通过：当前SHA全备带逐文件SHA-256，在独立internal网络和九个新卷中依次恢复MySQL/XXL-JOB、Redis、RocketMQ、SeaweedFS、Nacos和Grafana；九库Flyway/表数/代表行、Redis随机标记值、RocketMQ原key消息和SeaweedFS代表文件字节全部一致。恢复项目已停止，线上24容器ID在备份恢复期间保持且仅Gateway发布18080。随后Gateway上一不可变镜像回滚与当前恢复再次通过，214项对齐复跑为零无法解释差异；十应用回滚证据、当前镜像清单、根盘和备份校验和由`verification/operations-final.json`统一关闭。阶段22标记“已实现”，异机加密备份、断电和多节点HA后续。

2026-11-17阶段22运维手册与隔离恢复工具已建立：备份按UTC与Git SHA创建受限目录和全文件SHA-256，恢复使用独立internal网络及九个新卷，按组件顺序运行以避免8GiB VM同时承载两套系统；明确禁止覆盖真实`.env`、删除卷、`down -v`和全局prune。Python语法及4项安全契约通过，真实VM演练前继续标记“开发中”。

阶段22首次备份尝试在四类一致性归档和原服务恢复后，因临时容器创建的tar归root所有而无法由部署账户递归收紧权限，恢复项目尚未启动。当前24个容器全部运行、健康组件健康且仍只有Gateway发布18080；工具改为在临时容器内把归档和Redis快照原子归还部署账户并设0600。失败证据见`verification/backup-restore-attempt-20261117T072738Z.json`，未删除卷或覆盖当前环境。

阶段22第二次尝试已通过全备校验和、新卷装载、MySQL逻辑导入及九库/Flyway对比，隔离XXL-JOB因恢复Compose遗漏原只读容器的`/tmp` tmpfs而在日志初始化时失败，后续组件未启动。恢复模型现从当前容器复制非敏感user/tmpfs运行约束到XXL-JOB、RocketMQ和SeaweedFS；当前环境未重建或切卷。失败证据见`verification/backup-restore-attempt-20261117T073239Z.json`。

阶段22第三次尝试已通过XXL-JOB恢复，Redis恢复门禁发现两项工具假设错误：Compose列表命令中的单美元会在注入env_file前被插值为空，且活动限流/会话键带TTL，备份到恢复之间逐库键数不应要求完全相等。工具现保持双美元容器展开，并以DB15无过期随机标记的值SHA-256作为字节恢复门禁；逐库键数仅作TTL观测。失败证据见`verification/backup-restore-attempt-20261117T073840Z.json`，当前Redis未改配置且标记已删除。

阶段22第四次尝试中隔离Redis启动命令已正确保留密码，但复制的健康检查仍含单美元并被Compose提前展开，健康门禁在数据校验前失败。现对Redis命令和健康检查同时执行双美元容器展开；当前业务Redis未重建，备份标记已按finally删除。失败证据见`verification/backup-restore-attempt-20261117T074441Z.json`。

阶段22第五次尝试确认Redis 7.4在`appendonly yes`的全新卷启动时先创建空多段AOF，不会把单独复制的`dump.rdb`当作权威恢复源；实例健康但标记缺失，门禁正确失败。工具改为显式SAVE后短停Redis并归档完整RDB/AOF卷，恢复时整体解包到新卷，继续用标记SHA-256验证。失败证据见`verification/backup-restore-attempt-20261117T075238Z.json`，当前业务Redis已恢复且标记清理。

阶段22第六次尝试已通过Redis完整卷及标记SHA-256恢复，隔离RocketMQ Broker因备份目录递归收紧把ACL文件由当前运行的0444改成0400，容器UID3000无法读取而健康失败。备份根目录继续0700，两个只读ACL文件恢复为当前运行一致的0444，既允许容器读取又不允许其他用户遍历父目录。失败证据见`verification/backup-restore-attempt-20261117T075728Z.json`。

2026-11-17阶段21最终对齐门禁通过：冻结单体214项、九服务运行OpenAPI和Gateway对外操作集合为214/214，安全声明214/214一致；181条必需认证与33条公开/可选认证路由按OpenAPI内容类型完成无副作用探测，未出现认证绕过或5xx。九服务聚焦证据、四类并发证据、六类资金证据以及九库51业务表/97非Flyway表/九账号跨库1142完成绑定，无法解释的业务差异为0。128项operationId和177项响应声明差异作为已解释文档漂移继续显式保留；通用导出模板的领域重复声明按Gateway权威owner解析并单独记录。证据见`verification/parity-final.json`与`database-boundaries.json`，阶段21标记“已实现”。

2026-11-17阶段21权限探针发现客服附件上传缺少multipart `file`字段时返回500；单体已通过通用请求绑定异常返回400，因此只修复微服务专用异常处理器为相同`INVALID_PARAMETER`语义。`85abceb`镜像完成三条真实Gateway 400、八表零写入、35项实际公开操作、旧镜像回滚与当前恢复、只读根及唯一18080端口复验。首次门禁把共享路径数误当操作数并自动恢复旧镜像，修正后4项部署契约通过；证据见`verification/support-multipart-parity.json`，本缺陷标记“已实现”。

2026-11-17阶段20终验完成：源码门禁确认20个XXL-JOB处理器/19个文件全部使用`XxlJobTrace`，6个业务`@Scheduled`仅在XXL关闭时回退，SSE心跳作为唯一无业务写入例外；运行库20个Roamly任务全部启用、串行有界且存在成功记录。VM上24容器运行、0不健康、仅Gateway 18080公开；Prometheus 12/12目标`UP`，Tempo覆盖十应用，Loki覆盖22个要求标签，本轮近30分钟2536行应用日志对已知密钥、Bearer和原始密码赋值扫描均为0，Grafana保持3数据源11面板。公开Actuator和内部路径均为404。本期阶段20标记“已实现”，外部告警通知、TLS和多节点HA转入生产化清单，证据见`verification/observability-final.json`。

2026-11-17 Discovery无关键词修复和恢复门禁已完成VM终验：`e70259d`的Bootstrap 10项通过、夹具0，最终Seata/查询门禁再次通过；P95为93.547ms，Product/Trade/Discovery实例不变且仅Gateway发布18080。`discovery-bootstrap.json`和`discovery-final.json`已更新为当前SHA，本轮待复验状态改为“已实现”。

2026-11-17 VM根盘通过定向、引用闭合的构建制品清理从78%降到73%；未执行全局prune，24个运行容器和45个数据卷保持，当前及直接回滚镜像、挂载release和恢复档案均保留。证据见`verification/vm-build-artifact-cleanup.json`。

2026-11-16 Discovery第三轮Bootstrap已稳定使用认证手动触发，但Product重启后的三次恢复执行在15秒内均命中JVM DNS旧端点并返回网络不可达；脚本精确清理并恢复上一版本。门禁现把同类受控网络恢复扩展为5秒间隔、最多8次，任何业务类500仍立即失败。失败证据为`verification/discovery-bootstrap-attempt-20261116T155843Z.json`，数据库、卷、业务夹具和公开接口未改变。

2026-11-16 Discovery Bootstrap第二轮门禁因直接写XXL下一触发时间的调度预读竞争未产生执行日志，240秒后安全回滚。日志时区归一后确认没有调度风暴；门禁已改为认证调用内网管理端手动触发，地址覆盖强制为空，凭据不输出。22项离线测试、Python语法及一次真实无夹具手动执行200通过；失败证据为`verification/discovery-bootstrap-attempt-20261116T155159Z.json`，完整复验待提交后执行。

2026-11-16 Discovery当前镜像首次发布在Bootstrap来源中断恢复门禁失败并自动回滚：Product恢复健康后的首个调度仍遇到短暂网络不可达，旧工具因只筛选期望200而超时。现改为读取真实终态，只对网络不可达/连接拒绝执行最多3次有界重触发，业务异常不重试；21项离线测试和语法通过。失败证据为`verification/discovery-bootstrap-attempt-20261116T154148Z.json`，夹具、卷、数据库版本和上一运行版本均安全。

2026-11-16阶段20补Trace时发现Discovery合法无关键词查询返回500，根因是微服务窗口排序拼出MySQL 8.4不支持的`ORDER BY 0 DESC`。单体始终使用CASE表达式且运行语义正确，无需同步修改；微服务已改为有/无关键词统一使用同一CASE，保持原代表券排序业务规则。2项SQL契约已添加；其模块回归、VM公开接口和P95复验现已由2026-11-17的Discovery终验完成，本段保留为过程记录。

2026-11-16 Product Seata UNKNOWN Outbox恢复已统一到XXL-JOB并通过VM：`productGlobalOutcomeRecovery`仅在Seata与XXL同时启用时加载，原本地轮询只在Seata启用且XXL关闭时加载。`4a53604`完成19组检查，HELD保持原事件且调度失败可见，审计任务/Broker/Inbox、旧镜像失败、当前恢复、V2、OpenAPI、只读根及唯一Gateway 18080均通过。前两次门禁发现并修正调度在途竞态和审计/发现事件混查，均自动回滚且夹具清零。Java 5项、部署契约4项、Product compile与Python语法通过；本子项“已实现”，阶段20继续进行其余终审。

2026-11-16 Grafana 11面板已完成VM定向部署和持久化复验：新增Seata事务、消息投递重试/积压信号及XXL-JOB任务失败信号三块面板，Grafana代理实际执行对应PromQL/LogQL，并确认三数据源、10个健康应用、12个抓取目标、SQLite强制重建持久化、只读根和唯一Gateway 18080。首次运行因旧固定Tempo Trace超过查询窗口安全回滚；工具改为每轮经Alloy私有OTLP注入当前无敏感Trace并按traceId等待返回，最终通过，证据仅保存SHA-256。消息面板是日志信号而非精确RocketMQ队列深度；阶段20仍待调度互斥、日志脱敏和Trace覆盖终审。

2026-11-16 Grafana阶段20面板继续开发：运行总览由8块扩展为11块，新增Seata事务状态PromQL、消息投递重试/积压LogQL信号和XXL-JOB任务失败LogQL信号。消息面板明确不是精确队列深度，避免把日志计数冒充Broker权威状态。部署门禁将真实执行三条查询并复验三数据源、SQLite持久化、只读根与端口隔离；当前JSON、Python语法和2项离线契约通过，VM定向部署待完成。

2026-11-16 Seata exporter及十应用Prometheus采集已完成VM验收：官方Seata 2.5.0 compact exporter在双资源AT探针后产生`seata_transaction`；Gateway、九个业务应用、Seata和Alertmanager共12个目标全部`UP`，十个JVM应用标签和Seata PromQL均通过。Prometheus配置与规则校验、运行镜像绑定、公开Actuator 404、只读根、无额外端口及唯一Gateway 18080通过。证据见`verification/seata-deployment.json`、`seata-transactions.json`和`prometheus-deployment.json`；阶段20仍因Grafana任务/消息/事务面板和最终告警日志闭环保持“开发中”。

2026-11-16 Seata失败验收事务已完成受控恢复。历史Discovery终验失败运行留下单笔`RollbackFailed`、一条Product Undo、一个分支和三把锁，根因是协调器先处理全局回滚、后处理Product分支注册，而旧清理逻辑未等待异步分支恢复。终验脚本现在检测到商品锁即保留夹具；专用工具默认只读，严格匹配状态、分支、三把锁、四项Undo及商品/Outbox/回执/订单/投影空集后，显式原子清理技术记录且未删除业务行。VM重启同时暴露Nacos尚未就绪时Seata曾自动重试，最终服务恢复；运行门禁改为只检查本次UTC重启窗口，随后重启、注册、协调库边界、日志、只读根和唯一18080端口通过。13项离线测试和Python语法通过，证据见`verification/seata-failed-transaction-recovery.json`与`seata-runtime.json`；阶段20仍为“开发中”。

2026-11-16 阶段13与`GET /v1/shops/discovery`最终验收通过，公开接口实施矩阵正式收口为214/214。真实下单验证Product Seata提交事件进入Discovery恰好一次，末端失败使库存和Outbox整体回滚；阻断同步回调后UNKNOWN不接受TC `Finished`，由Trade V6的5秒持久任务按原XID恢复。查询覆盖城市/分类/类型/关键词/定位、四排序、全候选排序后分页、销量与代表券选择、非法参数和Long字符串化；100次Gateway请求P95为78.623ms。自有夹具与触发器清零、Inbox防重事实保留，Product/Trade/Discovery容器ID未变化且仅Gateway 18080公开。证据为`verification/discovery-final.json`；此前“213/214”及“阶段13开发中”均为历史记录，阶段21全量单体对比仍待完成。

2026-11-16 Trade→Product全局提交回调可靠投递已实现并通过VM：`cc19926`完成trade正式V5→V6、独立空库V1→V6、10张表一致、两个执行器竞争、Product停机时恰好一次失败、恢复后同XID第二次确认、历史积压收敛、旧`21e8c21`应用在V6结构上健康运行及当前镜像恢复。5秒XXL任务最终启用，真实调度trigger/handle均为200并把待投递数清零；临时数据库、账号和容器均删除，应用保持只读根且仅Gateway 18080公开。此前门禁依次暴露空库等待、XXL JSON二次序列化、TriggerParam缺字段、任务未启用及异步读取竞态，均在自动回滚后修复并以离线契约固定。证据见`verification/trade-global-commit.json`；Discovery最终门禁已由上方后续记录完成。

2026-11-16 Gateway阶段在本期测试版范围内已实现：当前`dcf92a1`镜像完成214项精确路由基础上的CORS白名单、Redis DB4按路由20/40令牌桶、真实429、Redis停机稳定503及恢复、九服务OpenAPI/Knife4j、内部/Actuator/Swagger拒绝和唯一18080端口。当前Gateway又完成管理SSE 10项与商户WebSocket双Platform实例17项，覆盖权威会话、同店跨实例广播、异店隔离、Inbox单行和重复eventId抑制；测试夹具与临时副本均已清理。不可变上一镜像`784fd92`经SHA/image ID/release三重绑定完成定向回滚，公共面通过后在`finally`恢复`dcf92a1`并复验。离线脚本契约12项通过；无DDL、跨库权限、业务接口或状态机变化。证据为`verification/gateway-deployment.json`、`gateway-rollback.json`、`platform-realtime.json`和`merchant-websocket.json`；TLS、多副本及跨主机高可用列入后续。

2026-11-16 Discovery定制死信与受限重放子能力已实现并通过VM：`5d15bca`运行版本用129字符门店名的合法信封真实经历五次重试，业务Topic和固定死信各一条，Inbox/投影为0且最终死信日志成立；非法毒消息没有被重放。另一个合法死信夹具经严格白名单校验后按原body/eventId重放两次，Broker消息2条、Inbox仍1条且投影时间未变化。探针动态读取实际队列且无数据库凭据；应用容器、Discovery镜像、唯一Gateway 18080不变，临时凭据删除、投影夹具清零、Inbox防重事实和Broker消息保留，根盘74%。基础设施35项（7跳过）、探针5项、工具6项和VM闭环通过，证据为`verification/discovery-dead-letter.json`。阶段13仍因Seata商品分支、断电、多执行器、多Broker、TLS及阶段21保持开发中；既有磁盘清理仍仅涉及15个零引用、Git可重建历史发布目录，未删镜像、容器或卷。

2026-11-10 Discovery门店事件韧性子能力已实现并通过VM：`af55ce9`在真实Outbox/Broker/Inbox链路完成原eventId重投、旧版本、同版本旧/新时间和效果失败注入；重复未二次修改投影，乱序被版本时间栅栏阻止，超过数据库列长度的合法信封使Inbox与投影同时回滚，并以原eventId防重墓碑停止重试。16项脚本测试、Python语法、Maven聚合打包和10组VM门禁通过；旧Merchant/Discovery回退及当前恢复、夹具归零、只读根和唯一18080均通过。证据为`verification/discovery-shop-events.json`。本子能力标记已实现；阶段13与公开接口仍因Seata商品分支、定制DLQ/重放、断电、多执行器、多Broker、TLS和阶段21保持开发中。

本次VM重跑前按verified/回滚引用、容器挂载、硬链接和Git可重建四类门禁，精确清理15个未引用历史发布目录（分配块合计约3.92GiB）和1个无人使用的失败镜像；根盘从75%降至73%，当前`af55ce9`发布完成后为74%。`a40b8f4`准备制品、当前及回滚制品均保留，容器和卷数量不变，未执行任何全局prune、卷删除或数据库清理。完整对象与空间证据见`verification/discovery-shop-resilience-disk-cleanup.json`。

2026-11-10 Discovery全量Bootstrap子能力已实现并通过VM：`ee8ceee`完成独立执行器和每日03:30串行任务、两套最小权限Ed25519身份、真实55页门店/2页商品遍历、Product中断失败关闭及原runId续跑。版本99并发新事实保留，运行中新增缺源投影保留，运行前陈旧投影清理，最终页大小200；源非法行0、夹具0。旧Discovery在V4健康回退后当前OpenAPI逐字节恢复，Merchant/Product镜像、Finance V9、无主机端口和只读根约束不变。首次缺身份失败`a0eaa22`已安全恢复并保留诊断证据。Discovery与infrastructure共69项通过（8项条件跳过），部署脚本20项和Python语法通过。证据为`verification/discovery-bootstrap.json`；本子能力标记已实现，但阶段13与公开接口仍因Seata商品分支、定制DLQ/重放、断电、多执行器、多Broker、TLS和阶段21保持开发中。

2026-11-10 Merchant→Discovery门店增量投影已实现并通过VM：`08ba94b`完成正式V4→V5与空库V1→V5、版本1..7完整快照、独立ACL、五秒XXL、两类中断和跨版本恢复；`af55ce9`追加原eventId重复、旧版本、同版本时间裁决和Inbox效果失败回滚。旧Merchant/Discovery健康回退后当前SHA恢复，Product和Finance V9未变化，仅Gateway 18080公开，业务/投影/Outbox夹具0且Inbox防重事实保留。证据为`verification/discovery-shop-events.json`；门店增量及消息韧性子能力已实现，全量bootstrap也已完成；Seata商品分支、定制DLQ/重放、断电、多执行器、多Broker、TLS和阶段21仍未完成，阶段13及公开发现接口继续开发中。

2026-11-05 Product→Discovery商品增量投影已实现并通过VM：`c08c4f8`完成14组门禁，覆盖真实公开商品创建/更新、完整新快照、Product Pub-only与Discovery Sub-only ACL、Outbox→Broker→Inbox→投影、重复和版本/时间栅栏、毒消息事务回滚、消费者重启/停机、Broker停机保留同eventId及恢复、旧Product合同回滚、首次Discovery缺席回滚与当前恢复。Product V2、Discovery V4、Finance V9不变，实际OpenAPI/Knife4j、跨库1142、24组件、唯一18080和夹具/Outbox清零通过；Inbox防重事实按保留策略保留。商品增量子能力标记已实现，但Merchant门店事件、全量bootstrap、Seata分支、定制死信和阶段21未完成，阶段13及公开发现接口继续开发中。

2026-11-05 Discovery第三次复验前修正Broker故障断言：商品新快照已通过真实投影、重复/乱序/时间栅栏、毒消息回滚、Discovery重启和消费者停机恢复；Broker停机时v4商品事实正常提交，Outbox以同eventId重试9次。脚本原错误等待`PENDING`，现按既有`JdbcOutbox`契约检查`SENT`、attempts增长、租约释放和下一重试时间；Broker确认后才允许`CONFIRMED`。失败流程恢复旧Product、Broker和23组件，Discovery及指针保持缺席、夹具清理完成。此项只修验收门禁并增加离线测试，不改变业务逻辑、DDL或公开契约；完整复验待执行。

2026-11-05 Product草稿更新快照缺陷已完成本地修复：主表条件更新和子表替换后在同一事务重读商品，校验门店/版本，再以完整新快照写审计和Discovery Outbox并返回；重读异常会整体回滚。部署断言改为分别读取Inbox、标题和版本。2个测试类10项、Product/Discovery聚合compile、Python语法和34项部署安全测试通过；无DDL、依赖、公开接口、权限和业务状态机变化。单体原路径已重读最新商品且审计不携带快照，无同类缺陷，因此未修改。VM完整链路复验待新提交执行，阶段13仍开发中。

2026-11-05 Discovery二级release精确清理和第二次真实复验已执行：132个无保护引用且Git可重建的候选中只删除达到Broker余量所需的最少72个，释放约32.70GB，根盘89%降至73%；60个其他候选、21个保护目录、304镜像、25容器、45卷、ba31准备制品、当前/直接回滚和恢复数据保持，未执行任何prune或卷/容器删除。Product专属账号`SEND_OK`及真实事件投递已通过，事件进入Discovery Inbox一次，但v1投影标题为空；脚本安全恢复原Product、Discovery缺席和业务夹具0。根因已定位为Product草稿更新后使用旧锁定实体生成完整快照，且验收`CONCAT`对NULL的判定隐藏了“行存在但标题为空”。阶段13继续开发中。
2026-11-05 Discovery门店增量本地实现完成、运行验收待执行：merchant V5新增独立`shop.discovery_version`并从治理版本回填，建店/治理/点评成功事实与完整`ShopDiscoveryChanged`在本地事务提交；专属发布器不会领取既有不完整`ShopReviewChanged`，且与实时通知使用不同生产身份。discovery新增独立门店消费组、Inbox去重和版本+时间投影栅栏，bootstrap同版本也拒绝较旧快照。六模块330项通过（8项条件跳过）且compile成功。真实V5迁移、ACL、XXL、Broker/MySQL、故障与跨版本恢复均未执行，阶段13和`GET /v1/shops/discovery`继续开发中。

2026-11-05 Discovery真实商品事件首次写入因Broker磁盘保护失败并安全恢复：Product创建已产生发现事件，但根盘89%高于Broker `diskMaxUsedSpaceRatio=75`，同eventId发送13次均未确认；独立product-audit探针复现code 14。原Product、Discovery缺席状态、finance V9、23组件、消费lag和全部业务夹具均已恢复。部署前置门禁现要求根盘低于75%，并在任何ACL/应用变更前用既有Product账号得到真实`SEND_OK`。二级保留审计与精确历史镜像清理完成前不再resume，阶段13和公开接口继续开发中。

2026-11-05 Discovery恢复部署门禁已加固：完整镜像引用审计0失败/0未解析，只精确删除9个无引用且可重建的旧trade镜像，根盘91%降至89%；无prune、无容器/卷删除，Broker、23组件、finance V9和ba31准备制品保持。resume新增精确image ID、revision、基础层、入口/用户/工作目录、JAR及Healthcheck摘要校验；基础digest标签缺失时以当前verified Gateway的完整公共基础前缀收口。finance前后真实V1至V9门禁，以及双verified指针临时文件原子替换和部分失败恢复均已加入。34项脚本测试、语法及diff检查通过。Discovery容器仍缺席，商品事件完整VM验收尚未执行，阶段13与公开发现接口继续开发中。

2026-11-05 Discovery首次部署启动修复开发中：显式resume已校验运行源码SHA、失败attempt以及Product/Discovery本地、远程、镜像内JAR三重摘要，并在不重新构建的情况下通过磁盘/Broker门禁。首次启动随后发现`ShopDiscoveryService`多构造器未标注生产注入入口，Spring以缺少无参构造器失败；V1至V4迁移成功但未进入业务夹具。源码现为生产构造器添加`@Autowired`并增加真实Spring上下文回归，6项Service测试和聚合compile通过。VM已恢复原Product，Discovery容器/指针不存在，投影与事件事实0，finance V9和其余23组件未重建；完整Product→Discovery验收待新SHA复跑。

2026-11-05资金租约数据库时钟收口已实现并通过VM：finance退款和结算的claim、过期扫描、重领、管理员FAILED重试及结果回写不再用应用`LocalDateTime`裁决`TIMESTAMP lease_until`，而由MySQL `CURRENT_TIMESTAMP(6)`统一生成和判断；锁定attempt返回数据库计算的`leaseActive`。FAILED人工重试现分类全部历史attempt：`SUCCESS/WAITING/RETRY_WAITING`、有效`PROCESSING`、未知状态及任何含`PROCESSING`的多attempt历史均409；全为`MANUAL_REQUIRED/FAILED`时复用按`created_time,id`最早attempt及原渠道键；仅单个数据库已过期`PROCESSING`可复用，重置SQL使用相同数据库门禁。新增V9按5至300秒配置硬上限中的最大300秒修正旧偏移租约，只处理异常lease元数据，不改变业务状态、金额、幂等、尝试次数或`next_retry_at`。37项聚焦测试、五模块274项聚合（finance 180、clients 59、infrastructure 35且7项环境跳过）及聚合compile通过；`0841f65`已仅定向部署finance并通过8组VM门禁：空库1..9/15表与正式V8→V9、12行owned迁移夹具、退款/结算配置30秒而SQL实测29秒、UTC/+08会话一致、未来/过期门禁、旧/过期owner结果拒绝、两真实JDBC事务barrier后单赢家、跨库1142、37项实际OpenAPI、23组件健康、唯一18080及原三任务/消费恢复。夹具、临时库和临时账号均0；证据见`verification/finance-execution-lease-clock.json`，首轮维护前权限假设失败单独留证且没有VM变更。13项部署离线测试及5项managed V9夹具测试通过；未重跑完整managed VM。阶段17/18因真实渠道、强杀、断电、多实例、其他业务时间字段、TLS及阶段21未完成而保持开发中；用户两份脏脚本未修改，本次未提交。

V9维护流程已完成：暂停原三任务并停止旧finance，确认消费离线、Nacos实例0/Gateway503及Seata/undo/UNKNOWN无在途事实；新维护镜像五项外部参与能力关闭，迁移/探针/清理后才恢复当前正常镜像。旧制品仅在network-none且从未启动的容器中提取静态合同，`workerRollbackVerified=false`，不得写成旧Worker或业务回滚成功。若失败只允许当前新静默镜像或保持finance停止；当前37项运行OpenAPI及真实XXL/消费在线已复核。

2026-11-05商户与管理端退款三写已实现：`POST /v1/admin/refunds`、`POST /v1/admin/refunds/{id}/retry`和`POST /v1/merchant/after-sales`以`eb2c66e`定向部署trade/finance，通过10组真实Gateway/MySQL/Seata/RocketMQ门禁。同订单消费者/管理员不同券并发双成功、40秒内结束，MySQL `lock_deadlocks`为1→1；覆盖待审不唤醒、管理员即时批准、双金额快照、幂等重放/冲突、四依赖503后同键恢复、trade停机已完成消费者请求重放、末端失败双库回滚、Broker中断恢复、FAILED复用原attempt/渠道键、唯一lease token与重复MQ去重。运行OpenAPI trade/finance各37项，跨库1142、旧镜像合同回滚和当前恢复、23组件健康/只读根、唯一Gateway 18080、夹具/限定nonce 0均通过。证据为`verification/managed-refund-writes.json`；同SHA前两轮因夹具时间及JVM选项日志误报安全回滚，保留attempt-1/2。公开接口由210推进为213/214已实现，仅`GET /v1/shops/discovery`仍开发中。该`eb2c66e`历史批次未修复绝对时间租约；现由`0841f65`完成V9专项运行验收，原历史证据保留。阶段17/18整体仍保持开发中。真实渠道、强杀、断电、多实例、TLS及阶段21全量parity未完成。本次未执行Git提交。

2026-11-05本批开发历史（退款最终验收见上）：finance三项写入口本地源码已完成；部署前审计发现消费者与管理来源跨库锁序相反的P1后暂停VM，现已新增trade只读券归属订单解析，并把消费者与管理来源统一为finance订单守卫先于trade订单/券锁。单券数量、消费者认证、404和公开幂等指纹顺序保持，内部GET仅允许`trade.refund.read`且拒绝Bearer/XID/幂等键/正文；已完成同指纹命令只有在Outbox具备相同XID/退款聚合的全局提交证据时才只读重放，trade停机仍可返回原结果，未知状态不会误判成功。五模块聚合532项通过、0失败/错误（infrastructure 35项含7项环境跳过、clients 59、trade 272、finance 166）。`3f193be`首次VM尝试在业务阶段失败关闭：Seata Feign向product只读展示GET自动透传XID，product按既有安全契约拒绝后trade返回503；旧finance/trade镜像已恢复、九类夹具清零且仅Gateway 18080公开，证据见`docs/verification/managed-refund-writes-attempt-3f193be.json`。源码已改为只在product只读调用期间挂起/finally恢复XID，库存写命令继续传播，clients 1项+trade 13项通过；`702e03e`已真实跨过该故障并完成首笔SUCCEEDED，后因验收脚本误用存储字段名安全回滚，见`managed-refund-writes-attempt-702e03e-1.json`；三写完整门禁现已由`eb2c66e`通过。discovery V4可恢复历史bootstrap和商品实时增量源码已完成：product完整快照Outbox、Seata XID提交确认/UNKNOWN有限恢复、公平发布，discovery专属ACL消费、Inbox同事务去重和版本/时间栅栏均默认关闭；五模块529项通过、0失败/错误、8项条件跳过。门店增量、真实Broker/ACL/MySQL、死信重放、全量bootstrap和VM仍未完成。本段开发时公开清单为210/214；最终为213/214已实现、1项开发中，阶段21仍未完成。

2026-11-05五接口并行批次已实现：`c78a1c4`迁移核销备注与可靠审计，`f690a8e`迁移公开门店列表/详情，`5a93f48`迁移公开资料与城市偏好；随后以运行OpenAPI和故障注入修正门店响应Schema、交易任务日志选择、资料文档表面与旧镜像基线，并在`2256b1f`、`45d4d43`、`5c56eb2`完成最终VM验收。三条链路分别通过14、10、9组检查，包含权限/校验/筛选/排序/分页、失败不改业务行且核销备注按契约记录脱敏FAILED审计事实、RocketMQ与platform恢复、内部Ed25519最小scope、依赖停机恢复、实际OpenAPI/Knife4j、跨库1142、旧镜像基线回滚、23组件隔离、唯一Gateway 18080及夹具清理。单体提交`6bbfea1`与`89f31c6`同步修复并发备注覆盖和大页码偏移溢出。本批无DDL或依赖升级；公开清单从200/214推进至205/214，剩余9项及阶段21/22继续推进，不能宣称全量业务零差异或生产切换完成。

2026-11-04商户与管理端核销四GET已实现：`592a95f`业务实现，`4de7da1`修正验收用户名后仅trade完成14组VM门禁、旧版四接口缺失及当前恢复后完整复验。302项聚合（7项环境跳过）及游标修正后19项专项零失败；31字段、历史快照、最新/历史退款差异、123候选跨批筛选后计数分页、两店/TRADE_READ/管理员混合错误顺序、三依赖故障、实际OpenAPI/UI、V5/V8、跨库1142及全部夹具清零通过。23组件健康、其余八应用保持，原27项操作及Schema不变，当前31项唯一操作。无DDL、依赖或单体改动；首次夹具长度失败已自动清理/回退，没有放宽原VARCHAR约束。证据见[核销验收](verification/redemption-queries.json)。接口清单现为200/214已实现，剩14项公开入口及阶段21/22完整验收继续推进，不能宣称全量业务零差异。

2026-11-04核销资金上下文已实现：finance运行`3ee2e15`镜像，207项聚合（7项环境跳过）及8项专项通过；10组VM门禁、旧版新操作缺失与当前恢复后完整复验通过。验证最新退款ID/活动状态、任意历史成功、三类结算批次明细存在性、100项与Long精度、读写身份双向隔离及并发重放、实际OpenAPI/UI、V8与跨库1142、七类夹具清零、23组件及其余八应用保持。原29项操作不变，当前30项唯一操作，独立凭据目录受限且不覆盖旧环境文件。文档与运行证据同步，无DDL、新依赖、公开接口或单体变化；trade业务接线和核销列表/详情继续待迁移，全量运行单体对比仍待阶段21。

2026-11-04商户核销收入明细已实现：merchant/trade运行`63ead07`镜像，424项聚合零失败（7项环境跳过）；10组VM门禁、旧版两新操作缺失和当前恢复后完整复验通过。验证核销员可读且原订单权限不提升、两店隔离、八项冻结金额、撤销/零值/大金额、状态即时生效/Token注销、merchant停机503恢复、实际OpenAPI/UI/八字段Schema、V4/V5与跨库1142、六类事实只读、七类夹具清零、23组件及其他七应用保持。原merchant 52项/trade 26项操作不变，当前各53/27项唯一操作，文档及运行证据已同步；无DDL、依赖、scope、网关或单体变动。下一项为finance退款/结算权威查询以支持核销列表/详情，全量运行单体对比仍待阶段21。

2026-11-04商户订单列表已实现：业务提交`e3e06dd`及启动修复`b0e3599`，当前merchant/trade运行`16cd7eb`镜像。413项聚合零失败（7项环境跳过）、10项专项和merchant compile通过；12组VM门禁、旧版两个新操作缺失及当前恢复后完整复验通过。验证经营门禁先于参数校验、角色与两店隔离、历史零补贴字段、六状态/稳定分页、状态即时生效与Token注销、merchant停机503恢复、实际OpenAPI/UI、V4/V5、跨库拒绝、七类夹具清零、23组件及其余七应用容器保持。启动循环改为延迟解析，夹具和内部命名按原约束/规则修正，不放宽业务；merchant原51项和trade原25项操作均不变，各新增1项，运行OpenAPI与契约已同步。无DDL、依赖、scope、网关或单体变更；其他核销查询和阶段21全量运行单体对比继续推进。

2026-11-04消费者券包列表与详情已实现：`934b91c`仅trade镜像通过13组VM门禁和旧版两接口缺失/当前恢复后完整复验。242项本地回归零失败（7项环境跳过），验证本人惰性过期、六状态筛选、默认/过滤分页、详情归属隐藏、当前展示、并发/NOW等值边界、三个依赖故障及过期提交边界；V2/V4/V5、跨库拒绝、八类夹具清零、23组件与其他八应用容器保持通过。文档、实际OpenAPI及分页/11字段Schema同步，无新依赖、Flyway、scope、网关或单体改动。后续继续商户订单与其他核销查询，全量运行单体对比待阶段21。

2026-11-03完成消费者主动取消`DELETE /v1/users/me/orders/{orderId}`。业务实现`4d027aa`，当前trade运行`33270f2`镜像；命名锁与时区夹具修正未改变业务源码。232项聚合（7环境跳过）及15项专项零失败，14组VM门禁及旧版健康回退/DELETE缺失和当前恢复后完整复验通过，覆盖归属/状态/204、双库提交及末端补偿、重复并发、支付/取消和真实XXL-JOB关单/取消双向、实际OpenAPI、V5/V2/V8、跨库拒绝、十类夹具清零及调度恢复。23组件就绪、其余八应用容器保持、Gateway唯一18080通过。根契约、数据文档、专题、运行OpenAPI及发布证据同步，无业务结构迁移、新依赖或单体改动；商户订单、券及其他核销查询继续迁移，全量运行单体对比仍待阶段21。

2026-11-03完成消费者订单详情`GET /v1/users/me/orders/{orderId}`，product/trade运行`0879d85`镜像。342项相关本地测试最终零失败（7项环境跳过）、单体1项首图回归通过并提交`6b91e1b`；11组VM验收及旧版健康回退/当前恢复后完整复验通过。消费者归属隐藏、五种券状态/序号/时间、各券关联、历史金额来源、当前封面规则、缺失与停用展示、三个依赖故障恢复、逐请求只读、V2/V4/V5、跨库拒绝、七类夹具清零、23组件及其余七应用容器保持均已验证。开发契约、数据库说明、实际OpenAPI和发布证据同步；无DDL、新依赖或网关变化。下一切片为消费者主动取消订单，全量运行单体对比仍待阶段21。

2026-11-03完成消费者订单列表`GET /v1/users/me/orders`和product最小商品展示批次，当前两个服务运行`2615311`镜像。334项本地聚合零失败（7项环境跳过）及10项聚焦通过，11组VM验收与跨版本恢复后完整复验通过，覆盖102候选先筛券型再COUNT/分页、两用户隔离、售后聚合、历史金额/补贴/来源、空/删除关联、依赖故障恢复、逐请求只读、V2/V5、跨库拒绝、夹具清零及23组件健康。参数展开另验证2^53以上与Long上界精度。开发契约、数据文档与实际OpenAPI同步，无DDL、依赖或单体业务变更；订单详情/主动取消、券及其他查询继续迁移，全量运行单体对比仍待阶段21。

2026-11-03完成管理端订单详情`GET /v1/admin/orders/{id}`及商品、门店两个签名只读摘要。实现`8732f4d`、两次夹具约束修正后当前三服务运行`c944436`镜像；18组VM门禁和跨版本恢复后完整复验通过。历史订单与当前摘要分离、未发布/停用记录展示、空/删除关联、三个依赖故障恢复、逐请求三库只读、夹具清零、V2/V4/V5、实际OpenAPI、其余应用容器保持和23组件健康均验收通过。单体同步修复逗号图片首图越界，提交`61a50ba`，本地1项回归通过。微服务聚合483项零失败（7项环境跳过）及后续详情7项聚焦通过。文档、数据边界和运行导出同步；其余订单/券/核销查询与全量运行单体对比尚未完成。

2026-11-03完成管理端订单列表`GET /v1/admin/orders`迁移。实现提交`6a8b30b`，夹具用户名修正`745a46b`；当前trade部署后者构建的SHA镜像。原`TRADE_READ`鉴权、六种状态、稳定分页、字符串ID、零补贴摘要口径和订单只读保持。infrastructure 33项（7项环境跳过）、clients 45项、trade 125项零失败，10组VM门禁及回退/恢复后完整复验通过，证据见`docs/verification/trade-admin-orders.json`。开发契约、数据库说明和运行OpenAPI同步；订单详情、消费者/商户订单券查询及全量对齐仍未完成。

2026-11-03阶段22正常重启恢复门禁子项已实现。VM重启后23个组件就绪，九应用镜像与远端各自权威发布清单一致、应用只读根保持、无OOM、仅Gateway 18080对外；八服务250项运行OpenAPI与导出一致，城市/分区200、内部与Actuator404，检查期间无新增重启。首次检查发现identity导出遗漏两个已有内部GET，经源码与历史验收核对后更新。六项门禁单测、Python语法和服务边界校验通过，证据见`docs/verification/vm-reboot-recovery.json`。不修改业务、数据库、依赖或远端配置；完整备份恢复、断电和全量对齐仍未验收。阶段22整体开始开发中，阶段20继续开发中。

2026-10-27。用户批准的22阶段仍是完整目标，当前尚未完成全部迁移，不能切换单体流量或宣称严格业务零差异。

## 已落地的范围

| 范围 | 已完成的实际验证 | 未完成部分 |
|---|---|---|
| 仓库与边界 | 独立仓库、开发/数据契约、51表唯一归属、静态违规反例、真实9账号跨库拒绝 | 后续领域仍须持续执行边界校验 |
| 行为基线 | 214真实OpenAPI操作、51表结构、19项原业务/鉴权样例及22项账号安全场景，重复支付一张券一条冻结账本 | 全权限、核销、退款、结算、并发和故障基线 |
| 技术栈 | Boot4.0.8、Cloud2025.1.3、Alibaba2025.1.0.0依赖解析；Boot4文档/鉴权/校验、MyBatis、Redis、Flyway真实运行；Seata 2.5.0协调器、双资源探针、product/trade真实下单及过期关单提交/回滚通过；XXL-JOB 3.4.2 Admin及过期关单等任务已在Java21内网运行 | RocketMQ延迟关单、其余业务事务与观测恢复仍待完成；Nacos真实注册/LB/重启已通过 |
| 数据 | 独立MySQL/Redis；九库当前V2至V8；51业务表、36通用技术表与4服务专用技术表；原业务字段/索引及批准演进已核对 | discovery投影与各领域开发种子 |
| 事件底座 | 5项真实MySQL测试；identity审计Outbox→Broker→platform Inbox与审计事实；Broker故障恢复和相同eventId强制重复投递去重；platform实时刷新消费与签名Redis双实例SSE投递已通过VM；merchant审核/治理生产及Broker故障恢复已通过VM；管理员会话失效Outbox→Broker→Inbox→签名Redis双实例SSE断连通过 | 其他业务域实时生产、版本防旧 |
| 网关 | 214路由的真实HTTP转发测试、内部路径拒绝、清除伪造身份头、VM健康与失败状态 | CORS、限流、实时协议、文档聚合；注册发现和可信地址已通过 |
| identity | 13项消费者认证/账号安全/摘要/签到、管理员认证会话4项、私有资料3项、注册Outbox、管理员查询2项、管理员治理5项及受控管理员摘要；RocketMQ审计生产、platform Inbox消费与重复投递去重、XXL-JOB投递；注销/改密/角色变化/停用/重置的跨platform实例SSE失效联动 | 完整资料、其他业务域事件 |
| merchant | 阶段9全部范围已通过VM：公开字典、真实定位、认证、账号安全、头像、内部权威会话、动态门店摘要、公开入驻、审核、员工、门店治理及消费认证点评；审核/治理实时Outbox、RocketMQ发布、platform Inbox与本实例SSE链路及入驻申请同步导出已完成VM验收 | 其他业务实时生产、跨实例扇出、阶段20无人值守恢复 |
| product | 公开查询、商品媒体、商户草稿全流程、主动下架、管理端审核/补贴、库存、销量、交易内部能力和商品同步导出已完成VM验收 | 单体无商户上架接口，不新增该业务动作 |
| platform | 管理员审计查询/接收与三别名同步导出、商户申请与门店治理审计白名单、RocketMQ Inbox去重、有限死信与受限重放；媒体子项及XXL-JOB清理已通过VM；管理端票据/SSE建连13项、实时Topic到本实例SSE 9项、merchant真实业务事件链路14项、管理员会话本实例及双实例失效各14项、业务刷新双实例14项、merchant WebSocket 17项VM验收通过 | 其他业务实时生产、其他通用媒体 |
| 运维 | SSH公钥、SHA标签和内容镜像ID、非root、仅18080、容器健康、真实回滚再恢复且账号保留 | 全组件部署、备份恢复、观测告警与阶段22交付 |
| 观测 | 五个运行服务的Micrometer与应用Trace、Prometheus 3.14.0、Grafana 13.2.2、Alertmanager 0.34.1、Loki 3.7.8、Tempo 3.1.0/Alloy 1.20.1；HTTP、OpenFeign、identity与merchant RocketMQ、五个XXL-JOB任务Trace均已通过VM验收 | 其他业务消息生产与外部告警通知 |

阶段1、5、9、11至19已实现；2、3、4、6、7、8、10、20、22继续开发中；21未实现。阶段17/18已在本期Mock渠道测试版范围内完成退款、资金结算、各服务归属导出、V9绝对租约及两次真实进程强杀恢复：退款和结算均在数据库租约过期后复用原渠道幂等键恢复且无重复资金事实，证据见`verification/finance-fault-recovery.json`。真实渠道、整机断电、多主机Worker与TLS保留为生产化后续项，不阻塞本期阶段关闭；阶段21全量零差异仍未完成。阶段19的support 35项客服HTTP操作、消费者/商户/管理端主链路、公开附件、最小交易上下文、platform客服私有对象、审计恢复、SLA刷新与空闲关闭均已完成VM分项验收。基础数据迁移和共用技术子项提前实现不表示全项目已经完成阶段21零差异验收。

2026-10-29阶段20继续统一无人值守任务：support审计Outbox的`supportAuditDelivery`已完成本地190项回归和VM 10组门禁，启用执行器时关闭原进程内轮询，并通过platform中断、同eventId恢复、旧镜像失败和当前恢复复验。本子项已实现；阶段20整体状态仍为“开发中”。

同日完成product审计调度统一：独立product执行器与`productAuditDelivery`通过本地194项回归和VM 18组门禁，覆盖停用零领取、真实商品审计、Broker中断、原eventId恢复、Inbox去重和跨版本恢复。本子项已实现；阶段20整体仍保持“开发中”。

## 2026-10-23 product商户商品复制（已实现）

已完成公开复制接口、product七表本地事务、预分配全局Long目标ID、生命周期重置、复制审计Outbox，以及platform私有媒体对象复制和V6目标绑定。跨员工授权只基于当前账号角色与商品门店归属，不错误依赖源媒体上传人。首轮VM发现product Feign签名白名单缺少复制路径，`4f62baa`增加路径及真实HTTP签名回归后完成11组VM检查。

最终验证覆盖权限/隔离/非法ID、任意源状态、120字符标题、显式ID、七表事实、三个独立媒体对象及源对象不变、platform故障无product写入、RocketMQ Inbox和审计恰好一次、实际OpenAPI/Knife4j、Gateway隔离、V2/V6、夹具清理、上一版本回滚、当前恢复、只读根和唯一18080。product/platform运行`4f62baa`构建镜像，证据为`docs/verification/product-copy.json`；阶段12仍等待上架、库存、销量与交易内部能力。

Gateway构建兼容补充：项目不使用JSON转gRPC过滤器，已显式关闭Spring Cloud Gateway 5.0.3的对应可选自动配置。该过滤器会引用未引入的非shaded gRPC Netty类，而RocketMQ传递的是shaded实现；关闭后不改变现有HTTP路由和业务协议。

## 实际提交

以下都是本地真实提交，未推送。每条提交正文按用户工作流记录变更、文档、实际验证与未验证项，可用Git查看完整记录。

| SHA | 提交摘要 |
|---|---|
| 25cf3b5 | chore(bootstrap): 初始化微服务仓库与开发契约 |
| 733a902 | build(bootstrap): 补齐聚合工程并校验单体表归属 |
| 11ff216 | test(baseline): 固化214项MVC契约与51表结构证据 |
| 80c5d6e | build(platform): 验证Boot4文档鉴权与依赖解析基线 |
| dfef5a5 | test(baseline): 采集隔离单体真实接口与交易基线 |
| 2628b0d | build(infra): 验证独立数据库与51表Flyway归属 |
| a275a2b | feat(gateway): 实现214项精确路由与外部安全边界 |
| ba5d951 | fix(baseline): 按完整运行时校正OpenAPI操作ID |
| a8e3cf5 | build(deploy): 固定可用Java21镜像与容器健康探针 |
| 6464ca2 | feat(identity): 迁移消费者认证并验证真实数据库行为 |
| d40dc09 | build(deploy): 记录网关验收并提供身份域定向部署 |
| 34cbdaa | feat(platform): 验证本地事件原子性与命令并发去重 |
| 3d7dbe5 | feat(identity): 将注册事实纳入本地Outbox事务 |
| ed8d9ae | fix(deploy): 对齐上海时区并保留网关已接入服务 |

其后提交记录本轮边界检查、部署证据、回滚演练和进度总结，不虚构完整阶段完成。

## 明确保留的限制

- 原单体仓库和既有业务数据未修改；基线采集使用新的隔离容器。
- 目前运行MySQL、Redis、Nacos、Gateway、identity、merchant、platform、content、product、trade、finance、RocketMQ NameServer/Broker、Seata Server、SeaweedFS、XXL-JOB Admin及六个观测容器，共22个健康或经专用端点确认可运行的容器。隔离单体基线依赖已停止并保留数据。Nacos发现、RocketMQ发送/查询/重建恢复和ACL 2.0、Seata协调器与真实下单AT事务、SeaweedFS S3、XXL-JOB Admin及观测栈均已恢复。

### 2026-10-14 SeaweedFS S3基础设施（已实现）

MinIO社区版已归档且不再提供后续社区安全修复，因此按主流维护要求将对象存储运行时调整为SeaweedFS 4.47，应用侧仍保持标准S3协议。提交`def5b35`固定镜像摘要并以非root只读容器部署，私有桶、最小读写身份、权限0600凭据和独立持久卷均已生效；真实Put/Get/Delete、匿名403和容器重建后对象恢复通过。后续`882b7b5`已完成platform临时经营媒体业务接入；绑定与清理调度、断电、多节点复制和异机备份仍未实现。

## 2026-10-14 Seata 协调器部署验收

`6bb62ca fix(infra): 配置Seata外部数据库驱动目录`对应镜像在VM运行：Apache Seata 2.5.0发布内容、Java 21、MySQL Connector 9.7.0均固定摘要或SHA256。协调器只使用独立`roamly_seata`系统库和受限账号，在Nacos `roamly-dev/SEATA_GROUP`中保持一个健康实例；容器无主机端口、非root、只读根文件系统。

重启后Nacos注册和五张系统表恢复，协调器账号读取identity库与identity账号读取协调器库均被拒绝；9容器健康且只有Gateway映射18080。证据见`seata-deployment.json`和`seata-runtime.json`。此时尚不代表业务全局事务完成；后续双资源探针结果记录如下。

## 2026-10-14 Seata 双资源事务验收

一次性探针通过Nacos连接相同2.5.0协调器，在两个专用库各注册一个AT分支。成功场景两库均提交；第二资源SQL故障场景两个分支均完成二阶段回滚，值恢复且`undo_log`清零。协调器三张活动表在异步恢复周期后清零，业务数据库未被探针访问。

独立查询观察到提交`AsyncCommitting→Finished`，回滚同步返回`Rollbacked`后查询仍长时间为`Rollbacking`。这项证据直接约束后续实现：`Finished`、进行中、未知或查无记录不得解析为提交。超时、进程崩溃、服务间XID传播、Outbox结果适配和真实业务编排仍待完成。
- 业务事件已经持久化；identity管理员审计Outbox已在VM启用RocketMQ发布并完成Broker故障恢复，platform专用Inbox已完成真实消费和重复投递去重。其他业务事件仍未接入发布器，UNKNOWN事件不会发布，未接通的注册事件留在PENDING。
- Flyway提示其最新验证MySQL为8.1，实际8.4空库/增量迁移与校验已通过，该提示保留在依赖兼容记录。
- rollback JSON记录已执行的历史版本演练，deployment JSON记录当前版本。回滚应用不会降级或清空数据库。

## 下一段实施顺序

先完成注册/消息/事务中间件与可信服务调用，再补齐identity、merchant、platform、content、product及discovery；随后按计划完成trade订单支付核销、finance退款结算和support，最后执行全量行为、并发故障对齐与完整运维交付。任何真实依赖未就绪时，不用成功占位响应替代。

## 2026-09-19 账号安全增量

`e1f1a30 feat(identity): 迁移消费者改密与手机号换绑`，17项测试通过，9项实际OpenAPI，VM上22项账号安全场景与隔离单体逐项一致。身份域仍缺资料、管理员、内部身份；此次没有Seata/MQ成功证据。

`3581c88 test(identity): 记录虚拟机账号安全对齐验收`；`f47de0d fix(gateway): 可信转发客户端地址并保持登录失败窗口`。两服务f47de0d已部署，VM真实地址计数/伪造头验证通过；本地新增2签名、2路由、19 identity测试均通过（包含真实运行和Redis故障单测）。

## 本轮新增实际提交（截至注册发现验收）

| SHA | 提交摘要 |
|---|---|
| e1f1a30 | feat(identity): 迁移消费者改密与手机号换绑 |
| 3581c88 | test(identity): 记录虚拟机账号安全对齐验收 |
| f47de0d | fix(gateway): 可信转发客户端地址并保持登录失败窗口 |
| d74b392 | test(gateway): 记录真实客户端地址与登录限制远程验收 |
| dc9be89 | build(infra): 提供校验官方发行包的Nacos内部部署 |
| a5ceb6e | fix(infra): 在Nacos核心初始化前提供鉴权配置 |
| b7d1315 | fix(infra): 按Nacos官方约定传入配置目录 |
| 75ce55a | fix(infra): 为Nacos原生库提供受限临时目录 |
| 7cf6a39 | feat(discovery): 接入Nacos命名空间与受限服务发现 |

验收：注册中心75ce55a，Gateway/identity 7cf6a39。已执行Nacos重启保留账号/命名空间并自动重注册，以及应用回退f47de0d再恢复。期间测试账号保持可用，未降级数据库或删除卷。源码、证据和文档均在独立仓库，原单体仍未修改。完整22阶段未完成；下一项继续服务身份/Feign、RocketMQ与Seata，再推进其余业务域。

`90ff159 feat(identity): 提供签名服务身份与消费者权威内部查询`：21项identity测试、Feign协议测试、真实VM Nacos/OpenFeign探针通过；无公开探针端口，无业务表或V2迁移变化。

## 本轮新增实际提交（消费者摘要与签到）

本轮先完成本地真实运行验收：identity 模块 24 项测试全部通过，包含 MySQL/Redis 运行测试、OpenAPI、内部服务身份门禁、账号安全和管理员认证回归。管理员四项公开操作已同步到运行时 OpenAPI、逐操作基线和数据库说明；VM Gateway 部署及管理员请求回归已单独保存远程证据。

提交 `07817d8 feat(identity): 迁移消费者摘要与签到能力` 已部署到 VM；构建、容器健康、注册回归和 Gateway 公开接口验证通过。远程证据：`docs/verification/identity-deployment.json`、`docs/verification/identity-security-parity.json`、`docs/verification/identity-user-summary.json`。本阶段未修改单体仓库、旧数据卷或其他服务数据库。

提交 `d91a646`、`c2d7bc7`、`ba6f781`、`9bbaf7a` 完成管理员认证实现、回归测试、OpenAPI修正和 VM 验收；证据 `docs/verification/identity-admin.json`，同时重新通过摘要/签到和内部 Feign 远程回归。identity 完整资料、管理治理和 Broker 实际发布仍未完成。

## 2026-09-20 私有资料验收准备

消费者私有资料三项仍为开发中：同一组21项单体HTTP资料场景已通过，25项identity测试全部运行通过（0跳过），管理员登录401文档已修正。新增VM验证脚本将核对实际运行镜像、Gateway行为和SSH内网OpenAPI；不把本机HEAD当作已部署SHA。待新源码提交和部署验收后再更新接口状态。

## 2026-09-20 私有资料子阶段完成

- `1b5ea0d fix(identity): 补齐资料验收基线与管理员登录错误契约` 已部署VM。
- 25项identity真实运行与单元测试全部通过，0跳过；21项资料Gateway用例与单体一致，22项账号安全回归通过；当前三项资料操作已实现。
- OpenAPI从实际部署容器通过SSH读取；只对外映射Gateway 18080。未修改单体、旧数据库、任何Flyway或真实环境文件。
- 剩余：identity跨服务资料、管理员治理/审计/实时联动，其他业务域及Seata、RocketMQ、XXL-JOB仍未完成，22阶段目标不变。

## 2026-09-20 管理员边界验收准备

资料子阶段验收提交 `d2f5928` 已完成。继续补回管理员Redis故障503和损坏失败计数行为，新增7项故障测试及21项单体管理员会话/改密基线；32项本地测试全部运行通过，编译打包通过。虚拟机本次SHA验收尚待执行。

## 2026-09-20 本轮提交与最终运行状态

| SHA | 提交摘要 |
|---|---|
| 1b5ea0d | fix(identity): 补齐资料验收基线与管理员登录错误契约 |
| d2f5928 | test(identity): 记录消费者私有资料远程验收 |
| b9e0c3c | fix(identity): 对齐管理员认证故障与改密验收边界 |

当前identity运行b9e0c3c；本轮验收提交为文档和证据提交，不额外构建镜像。32项本地测试（0跳过）、21项资料对齐、21项管理员对齐及22项账号安全回归通过。实际OpenAPI、受限日志、容器健康已验证，只有Gateway映射18080。隔离单体临时依赖恢复到本轮开始时的停止状态，未删除数据卷。所有提交仅在本地。

下一未完成范围仍为管理员治理与platform审计/实时联动、身份域跨服务资料，以及merchant和其余业务域；Seata/RocketMQ/XXL-JOB及全量故障对齐不在本轮已验收范围。

## 2026-09-20 管理员只读治理实现准备

本子阶段迁移两项管理员查询接口及真实账号状态/强制改密门禁，36项测试0跳过通过，35项隔离单体查询基线通过，实际OpenAPI与51表边界同步。新源码尚待按SHA部署与Gateway验收；不把写治理及其审计/实时依赖标记已完成。

## 管理员只读治理本轮交付

`4ab4e25 feat(identity): 迁移管理员查询与权威权限门禁` 已部署VM。36项本地测试0跳过、35项新查询对比、21项管理员认证/改密和22项消费者安全回归通过；本轮共78项Gateway对比。两项管理员查询已实现，源码和文档同步，未引入依赖或Flyway变化。验收提交仅包含文档/证据，无须额外构建镜像。原单体仓库未修改，现存管理员未修改，无卷删除或.env覆盖。

下一依赖重点是platform审计接收和identity管理员内部权威查询，以便管理员写治理保留原审计与权限行为；merchant及其他业务域继续按原22阶段计划实施，未完成部分不标记已实现。


### 2026-09-20 管理员内部授权本地验收（开发中）

39项identity测试全部执行通过（0失败、0错误、0跳过），覆盖服务范围、签名重放/篡改/过期、必填权限参数、消费者Token隔离、权限变动/停用即时生效及强制改密。4项Feign真实HTTP测试验证查询串签名、最小DTO和503/超时不重试；相关模块compile、Python语法、51表归属与服务边界检查通过。实际OpenAPI为22项公开操作+3项内部操作，新增管理员操作声明ServiceIdentity AND BearerAuth。无新增依赖或Flyway；待提交SHA后部署并完成真实Nacos/Feign管理员探针及既有公开接口回归。


远程验收补充：ff08b10的9项管理员内部Nacos/Feign、消费者内部调用、35项管理员查询、21项管理员安全及22项消费者安全均通过。受限日志发现Nacos客户端默认user.home指向不可写目录，导致日志Appender报错；identity与有限验收探针显式设置Java user.home=/tmp，沿用现有64MB临时内存目录。该日志为开发验收临时诊断，不替代阶段20持久化采集；待修正配置的新SHA部署、日志与回滚复验。


### 管理员内部权威授权最终验收（已实现）

源码`ff08b10`及部署修正`54c7438`已交付，VM当前identity运行`54c7438`。39项identity测试和4项Feign测试全部通过（0跳过）；真实Nacos/OpenFeign的9项管理员检查通过，原消费者调用及双向scope拒绝通过。35项管理员查询、21项管理员认证/改密、22项消费者安全共78项Gateway对比通过。已部署OpenAPI含22项公开操作+3项内部操作，服务签名AND管理员Bearer、最小DTO与Knife4j均已核对。

回滚至上一已验证版本`4ab4e25`再恢复`54c7438`通过，回滚前账号仍可用；恢复后的内部调用和管理员公开接口复验通过。5个既有测试容器健康，只有Gateway公开18080；identity受限日志和两类探针无ERROR，临时会话文件已清理，旧.env和数据卷未覆盖/删除。Nacos客户端改用现有/tmp临时目录，持久化日志与完整观测仍属阶段20待实现。

本子项可供后续platform调用，不代表platform已迁移。下一范围为platform审计接收与原审计查询，再接管理员写治理；实时联动、商户身份、其他业务服务以及Seata/RocketMQ/XXL-JOB保持未完成。证据见`docs/verification/internal-admin-feign.json`、`internal-feign.json`、`internal-admin-operations.json`与`identity-rollback.json`。


审计查询本地验收：platform已具备独立启动、JDBC自有库查询、签名Feign授权和一项公开接口。23项隔离单体基线已采集，5项platform真实运行测试零失败零跳过，compile/dependency:tree及服务/表归属检查通过。实际OpenAPI已导出；当前VM新SHA部署尚待执行，状态开发中。详细范围和取舍见[Platform审计查询](docs/PLATFORM_AUDIT_ALIGNMENT.md)。


### 2026-09-20 阶段10审计查询子项最终验收（已实现）

platform运行`56a77af`，identity运行`1a78442`，gateway保持`7cf6a39`。`GET /v1/admin/audit-logs`已通过真实Gateway → Nacos → platform → 签名Feign → identity链路；23项单体对比包含完整错误响应，时间/排序/分页与SQL事实逐字段一致。5项platform运行测试在英文JVM下零失败零跳过，compile、dependency:tree、package、51表归属和服务边界检查通过；实际部署OpenAPI与本地运行导出完全相等。

部署中发现并修复两项差异：TIMESTAMP读取额外会话时区造成8小时偏差；Linux默认locale造成校验提示语言变化。保留单体连接设置与LocalDateTime读取，默认中文同时保留Accept-Language协商；没有放宽对比、改变业务规则或修改既有DDL。

平台停止/启动后21条既有审计记录保持不变，恢复后23项对比通过；6个测试容器健康，Gateway/identity/platform各有1个健康Nacos实例，仅Gateway发布18080，无固定上游覆盖。21项管理员会话及35项管理员查询回归通过，消费者安全22项已随identity公钥配置部署回归通过。受限最近日志无ERROR及敏感头标记，平台凭据权限0600，不持identity数据库或Redis凭据。

这是platform首个验收通过的版本：失败停止路径、停止/启动恢复已实测；跨版本回滚尚未验证，不能当作已完成。审计接收、业务提交/回滚结果投递、管理员写治理联动、媒体及实时连接未实现，阶段10整体仍开发中。证据：`docs/verification/platform-audit.json`、`platform-deployment.json`、`platform-operations.json`及`docs/openapi/platform-deployed.json`。

本子阶段实际源码提交：

| SHA | 提交 |
|---|---|
| 1a78442 | feat(platform): 迁移独立审计查询与权威管理员授权 |
| e306654 | fix(platform): 对齐审计时间读取与单体数据库会话 |
| 56a77af | fix(platform): 固定审计校验默认语言并保留请求协商 |

下一子阶段：先实现platform受限审计接收、唯一事件去重与追加事实，再实现identity事务完成后的审计投递；验证成功、回滚转失败、原因截断、投递故障不改业务返回，然后接管理员写治理。不得用当前查询fixture代替真实写入验收。22阶段总目标保持不变。

公钥合并后的回归补充：9项管理员内部Nacos/Feign检查、原消费者内部签名调用和双向scope拒绝均通过，探针临时会话凭据已移除。审计查询按独立服务身份运行，未新增公开探针端口。

本轮临时启动的隔离单体MySQL/Redis已停止并保留数据卷；微服务6个容器保持健康，原单体仓库无修改。Git提交均保存在本地，未推送。


### 审计接收子阶段最终验收（已实现）

源码`f01e1f0`已部署。11项platform真实HTTP/MySQL运行测试零失败零错误零跳过；其中6项新增测试覆盖签名/正文/上下文、scope、6并发幂等、内容冲突、500字校验、业务写后故障回滚与nonce存储503。实际OpenAPI已从本地和部署容器分别导出；声明必要签名头、内部ServiceIdentity和400/401/403/409/413/415/500/503，不改变公开查询权限。

VM通过16项签名接收/SQL检查及5项真实Nacos/OpenFeign检查，原23项公开审计查询与单体一致。虚拟机只信任独立验收调用方的身份域scope，生产identity尚未接入。审计请求必须在生产端事务结果确定后调用，本阶段不验证或宣称业务提交/回滚投递完成。

跨版本演练：恢复已验收的`56a77af`并比对运行镜像及实际旧OpenAPI，再恢复`f01e1f0`。57条原审计事实所有字段完整保留，同一命令重新签名后返回原回执；恢复后23项公开查询对比通过。6个容器健康，仍只有Gateway 18080公开；最近受限日志无ERROR/敏感头标记，未降级数据库或删除数据卷。旧版本没有接收接口，后续生产端须在回滚期间保留待投递命令。

证据：`docs/verification/audit-ingestion.json`、`audit-feign.json`、`platform-rollback.json`、`platform-runtime-tests.json`、`platform-audit.json`及`docs/openapi/platform-deployed.json`。生产端审计记录、提交/回滚转换、可靠投递与失败不影响业务、商户/其他领域scope、媒体和实时仍待开发；阶段10整体继续开发中。

本轮实现提交：`f01e1f0 feat(platform): 实现受限审计接收与事务幂等追加`。验收提交采用`test(platform): 记录审计接收与跨版本恢复验收`，只归档已运行证据、恢复脚本和状态，无需重建服务镜像。下一子阶段为identity管理员认证/治理审计的事务完成记录与可靠投递，继续保留原失败不改变业务返回的规则。


### 管理员认证审计生产子阶段最终验收（已实现）

identity与platform运行`0e95a8f`，Gateway保持`7cf6a39`。ADMIN_LOGIN、ADMIN_LOGOUT、ADMIN_PASSWORD_CHANGE已由真实identity请求产生，经本域Outbox和独立Nacos/OpenFeign服务身份投递到platform，包含改密事务成功和回滚。16项单体/微服务共同场景中的14条审计事实逐字段语义一致，未记录原始用户名、密码或Token。

本地46项identity测试、4项Feign与8项基础设施测试通过且零跳过；实际OpenAPI重新读取，identity仍22项公开+3项内部、platform仍1项公开+1项内部，公开契约无变化。编译、依赖树、打包、Python编译、51表归属与服务边界通过；Flyway保持V2。

VM的5项故障恢复验证通过：platform停止时管理员登录仍成功，Outbox保留失败尝试；identity重启后保留同一事件和会话；platform恢复后自动确认；仅对当次fixture模拟本地回执丢失并重投，平台仍为原auditId及一条事实。身份服务还回滚至上一已验证`1a78442`再恢复`0e95a8f`，原账号保持可用。22项消费者安全（部署时）、21项管理员会话、35项管理员查询、23项审计查询对比均通过。

实际生产私钥/受信公钥与单一platform.audit.identity范围已核对；Gateway/identity/platform均通过真实Nacos发现，无固定平台地址覆盖或跨服务库凭据。待投递审计为0，6容器健康，仅Gateway18080公开，受限最近日志与私钥泄露检查通过。临时单体基线依赖已停止，数据卷和原单体仓库未修改。

限制保持明确：VM当前identity管理员审计使用RocketMQ Outbox生产端，platform专用消费者Inbox、管理员会话跨实例断连及业务刷新跨实例分发已在后续子项实现；HTTP仅保留兼容回退。identity的XXL-JOB投递已由后续子项实现，完整观测及其他业务域事件生产仍待后续阶段；afterCompletion本地保存前崩溃或保存失败仍保留原单体同类缺口，不承诺零丢失。其他业务域与完整资料未完成，阶段8/10/20整体继续开发中。

证据：`docs/verification/identity-audit.json`、`identity-audit-operations.json`、`identity-audit-tests.json`、`identity-rollback.json`及既有接口回归文件。

本子阶段源码提交：`0e95a8f feat(identity): 接入管理员认证审计与持久化恢复投递`。验收提交使用`test(identity): 完成认证审计对齐与中断恢复验收`，归档实际证据、只读运维检查脚本及文档状态；唯一Java改动为JdbcOutbox注释澄清并已编译，无运行行为变化，无需重新构建镜像。下一子阶段为管理员写治理及其审计对齐。

### 2026-09-26 管理员写治理开发中

identity 已开始迁移原单体管理员创建、编辑、启用、停用和密码重置五项接口。实现保留 `ADMIN_USER_MANAGE` 权限门禁、用户名归一化、乐观锁版本、最后有效平台超级管理员保护、目标会话失效、错误码和五类审计动作；所有写入只落 identity 自有 `admin_user`，审计仍由本域 Outbox 投递 platform。4 项治理单元测试和 identity 模块编译已通过，真实接口、OpenAPI 和 VM 对比待完成，当前不标记已实现。

### 2026-09-26 管理员写治理最终验收

`46acecc feat(identity): 开发管理员账号写治理` 已构建并部署到虚拟机。真实 Gateway 验证创建、编辑、旧版本冲突、密码重置后的强制改密、停用登录拒绝、重新启用及五类审计动作到达 platform；当前运行 identity SHA 为 `46acecc760d962fa12da22c22deb364fc10adf9b`。部署 OpenAPI 已包含五个新增操作，未修改数据库迁移，仍为 V2。

4 项治理单元测试、identity 模块编译和打包通过；管理员查询35项、治理写操作7项场景和既有注册/账号安全回归通过。验收脚本只创建带 `gov-` 前缀的临时账号，未修改已有管理员或真实环境文件。证据见 `docs/verification/identity-admin-governance.json`、`docs/openapi/identity.json` 和 `docs/openapi/identity-deployed.json`。

本子阶段源码提交：`46acecc feat(identity): 开发管理员账号写治理`；验收证据将随本提交归档。完整 identity 资料域、merchant、交易资金服务、RocketMQ、Seata、XXL-JOB 和实时联动仍未完成。

### 2026-09-26 RocketMQ Outbox 适配器开发中

`roamly-infrastructure` 已接入 Alibaba BOM 解析的 RocketMQ client `5.3.1`。新增 `RocketMqEventTransport` 和 `OutboxDispatcher`：发送使用事件 ID 作为稳定消息 Key，Broker 接受后才确认 Outbox，发送异常保留租约并重试，不加入业务事务。dependency:tree、compile 和 4 项传输/确认/重试单元测试通过；RocketMQ Broker、服务配置、实际生产消费、死信和业务事件迁移仍未实现，identity 临时 HTTP 审计链路保持不变。


### 2026-09-26 RocketMQ基础部署与持久化恢复（已实现）

源码`92dd3c0`已在VM部署，官方5.3.1 ZIP经SHA512校验后使用固定Java21镜像构建。非root、只读根文件系统、独立持久卷及内网运行；真实Broker注册、Topic路由、SEND_OK、消息Key查询、两容器重建后相同消息ID/队列/偏移恢复通过。既有6个容器保持原ID，8容器健康，仅Gateway18080；网关健康和identity/platform未认证拒绝、外部internal拒绝通过。

| 提交 | 变化 |
|---|---|
| 63848f9 | 官方包校验、内网Compose、SHA构建部署与恢复脚本 |
| 368f177 | 修正YAML逗号导致的tmpfs挂载拆分 |
| 566662a | 等待真实Broker注册，延长正常停机宽限 |
| 92dd3c0 | 合法Topic名称、CLI异常检测和网关回归；当前VM版本 |

验证：Python语法、51表唯一归属、服务边界、diff检查和VM实测通过。无Java/OpenAPI/数据库结构变化，不把此前模拟测试算作本次真实消费验收。证据为`rocketmq-deployment.json`及`rocketmq-runtime.json`。验收提交采用`test(infra): 记录RocketMQ基础运行与重建恢复验收`，仅同步证据和文档，不重新构建镜像。

该记录之后已完成Broker ACL、逻辑Topic映射、identity审计生产及platform幂等消费，并验证Broker失败恢复和相同eventId重复投递。实时与死信部分能力、Seata协调器、XXL-JOB Admin及两个首批任务已在后续子项实现；订单延迟、退款执行、其他服务任务、断电/强杀、多副本或跨版本MQ回滚仍未验证。阶段4/6/20继续开发中，整体仍不能替代完整单体。


### 2026-09-26 RocketMQ ACL 2.0与Topic映射（已实现）

提交链：`dbb0122 feat(infra): 加入RocketMQ主题映射与ACL2访问控制`、`2ecce78 fix(infra): 补充消息权限探针脱敏诊断`、`922d5f6 fix(infra): 避免ACL多资源请求产生共享集合引用`、`c1fcb9b test(infra): 按挂载目标核对消息容器恢复结果`、`e42e6c6 fix(infra): 兼容消息容器日志读取参数`。

RocketMQ 5.3.1 ACL 2.0真实验收通过：管理初始化、发送/消费账号最小权限、Topic/Group白名单、实际传输映射、完整事件信封、错误签名/匿名/越权读写/管理操作拒绝，以及重建后的策略和消息恢复。凭据未出现在探针或受限Broker日志，6个既有应用容器未重建，8个容器健康，仅Gateway 18080。

本轮实际修复包括Fastjson共享集合引用、Docker挂载数组顺序比较和基础镜像`tail`参数兼容；每次均按工作流独立提交。证据：`docs/verification/rocketmq-acl.json`、更新的`rocketmq-deployment.json`。该基础验收当时未覆盖业务Outbox/Inbox；后续已单独完成identity审计链路。延迟/死信、NameServer鉴权、TLS、断电、多副本与跨版本回滚仍未验证。


## 2026-09-26 identity RocketMQ 审计生产验收

本阶段完成 identity 管理员审计从条件 HTTP/Outbox 适配到受控 RocketMQ 生产端的真实验证，未改变业务接口和审计规则。

- 代码：IdentityAuditPublisher 在 `RAY_AUDIT_TRANSPORT=rocketmq` 下复用既有 Outbox 租约、eventId 和确认语义，ACL 发送账号只允许 `roamly-domain-event`。
- 验证：Python 全脚本语法检查通过；identity 发布器 5 项测试通过；VM 真实登录事件可通过 `queryMsgByKey` 查询；Broker 停止期间 attempts 增长且事件未确认，恢复后同一 eventId 变为 `CONFIRMED` 并可查询。
- 证据：`docs/verification/identity-rocketmq.json`、`docs/verification/identity-deployment.json`、`docs/verification/rocketmq-acl.json`。
- 后续已完成：platform RocketMQ消费、Inbox去重和管理员认证审计落库，见`platform-rocketmq.json`。仍未完成：延迟/死信、Seata全局结果、NameServer客户端鉴权、TLS、断电/强杀和跨版本回滚。

本阶段 Git 提交：待提交 `test(identity): 验证RocketMQ审计生产与故障恢复`。

## 2026-10-14 platform RocketMQ 审计消费验收

`988e2cc fix(platform): 注册审计消费组并过滤共享事件`修复Broker关闭自动建组时消费者空转的问题，并让共享Topic上的非审计Tag安全跳过。ACL探针显式创建`roamly-platform-audit`组，重建后最小权限检查继续通过。

真实Gateway管理员登录事件完成identity Outbox→Broker→platform Inbox→operation_audit_log。仅对当次fixture重置Outbox投递状态后，同一eventId第二次发送并确认，attempts从1增至2，platform Inbox与审计事实仍各一条。公开接口、业务规则、Flyway和51表归属不变；死信、Seata、延迟消息和完整观测仍未实现。

## 2026-10-14 platform 审计死信验收

`9097818 feat(platform): 加入审计有限重试与死信发布`使用独立只写账号发布固定`roamly-dead-letter`。VM毒消息经历3次重试后在死信Topic仅出现一次，platform Inbox没有成功记录；同一镜像随后重新通过正常审计和重复投递去重。公开接口、Flyway和业务规则不变。人工重放、死信告警、Seata、延迟消息和其他消费者仍未实现。

`7cf34c6 feat(infra): 加入受限死信人工重放工具`增加只读死信/只写domain-event的最小权限账号。VM首次重放使用原eventId形成一条事实，第二次显式重放仍由Inbox去重为一条。工具不持数据库凭据、不新增HTTP入口；审批、保留告警、其他事件类型和中断恢复仍未实现。

### 2026-10-14 Seata结果查询与Outbox严格协调（基础组件已实现）

`8412bfe`新增无Seata依赖的通用状态来源和结果协调器，固定映射Seata 2.5.0全部21种状态名。只有`Committed`、`Rollbacked`、`TimeoutRollbacked`生成带观测时间的持久证据；`Finished`、进行中、失败、未知新状态和查询异常都保持Outbox不变。10项相关单元测试通过。

VM一次性SHA镜像探针复用相同适配器，双资源提交、第二资源SQL失败回滚、状态查询和约60秒异步清理再次通过。`e161dc2`增加真实InnoDB联调，基础设施25项测试零跳过，确认提交事件可领取、超时回滚事件取消、查询失败保持`UNKNOWN`。证据分别见`seata-transactions.json`和`event-storage.json`。本子项不变更Flyway、OpenAPI或业务规则；业务事务完成钩子、恢复调度、进程强杀和下单等编排尚未实现，阶段6继续开发中。

`274f06e`继续加入协调器驱动的1秒真实超时：两个专用资源均由300写到301后不主动完成，最终由AT回滚到300；查询从`Begin`进入清理后的`Finished`，两个`undo_log`和协调器三类活动记录均为0。9个既有容器健康，仅Gateway公开18080。该结果验证TC超时，不代表进程强杀、网络分区或多节点故障切换。

`7ee4274`增加UNKNOWN有限批量恢复基础组件，按最小年龄扫描最多100个不同XID并复用严格结果策略。真实platform InnoDB的28项基础设施测试零跳过；同XID两事件一起提交，超时回滚取消，`Begin`保持，重复解析不能覆盖证据。`event-storage.json`由提交后脚本生成。组件尚未加入业务服务调度、XXL-JOB或告警，阶段6仍开发中。

## 2026-10-14 merchant公开参考字典（开发中）

阶段9从不依赖商户会话的三个公开接口开始：`GET /v1/cities`、`GET /v1/shop-types`、`GET /v1/shop-types/tree`。可运行merchant服务、独立数据库读取、字符串业务ID、单体响应信封及V3确定性地域/分类种子均已实现，4项测试零失败零跳过。

提交`f85e771`镜像已定向部署VM：Flyway V1、V2、V3全部成功，真实数据量为城市2、区县6、分类16；三个接口经Gateway/Nacos逐字段通过，实际OpenAPI、Knife4j、operationId和公开安全声明通过。merchant不映射主机端口，环境仍只有Gateway 18080对外；identity、platform和merchant健康。本公开字典子项标记已实现，阶段9整体继续开发中；商户认证、入驻、员工、门店治理、区县接口和点评均未实现。

### 2026-10-14 merchant认证会话域（开发中）

迁入单体的商户注册、短信/密码登录、当前账号、退出和账号经营门禁，使用独立`merchant` Sa-Token登录类型、Redis数据库1及可信Gateway地址证明；两个`/v1/merchant/reference/**`接口随认证门禁加入。隔离单体与提交`a448a39`的VM镜像执行同一组28项无敏感信息场景，验证码限流/单次使用、注册、BCrypt密码、第五次失败限制、消费者Token隔离、退出撤销和受保护字典逐项一致。merchant 20项测试零失败零跳过，依赖、打包、服务边界及部署后11项OpenAPI权限契约通过。认证子项标记已实现；账号资料安全、入驻、员工、门店治理与点评仍未实现。

入口地址负向验证通过：直连merchant伪造内部证明返回401；经Gateway更换四类地址/内部证明头无法分散密码失败计数，第五次仍返回429。证据`merchant-gateway-address.json`不保存测试手机号、密码或Token。

### 2026-10-14 merchant账号资料与安全（已实现）

已迁入本人资料、昵称、换手机号和修改密码六项接口，保持单体的数据库行锁、旧值条件更新、版本递增、两分钟验证码、60秒限流、BCrypt校验及事务提交后注销全部merchant会话。提交`900b570`已部署，隔离单体与VM经Gateway执行的28项真实场景逐项相等；微服务26项测试零失败零跳过，实际OpenAPI六项契约与Bearer声明通过。

头像更新没有在账号资料子项提前实现：它依赖platform权威校验与绑定`business_media_asset`。platform两段式内部命令和merchant公开编排已在后续子项完成VM验收。merchant不跨库写媒体表，也不以只校验ID格式的占位逻辑冒充业务对齐。

VM当前10个微服务与中间件容器健康，仍只有Gateway公开18080；merchant使用独立MySQL账号和Redis数据库1，没有新增Flyway迁移。证据为`docs/baseline/merchant-account-samples.json`、`docs/verification/merchant-account.json`与`docs/openapi/merchant-deployed.json`。阶段9仍需继续迁移头像依赖、入驻、员工、门店治理、区县和点评。

### 2026-10-14 merchant真实定位解析（已实现）

已迁入公开`POST /v1/location/context`，以merchant自有城市/区县中心点和服务半径计算最近可服务区域，不接受客户端指定城市。提交`6a2af2d`已部署，隔离单体与VM Gateway的5项真实场景逐项相等，原认证和账号安全56项场景一并回归；微服务28项测试通过，没有新增DDL或跨库读取。

实际OpenAPI公开无Bearer，operationId和200/400/500响应与单体契约一致。10个运行容器健康，仍只有Gateway公开18080；受限日志没有ERROR级记录、明文手机号或凭据。证据为`docs/verification/merchant-location.json`和`docs/openapi/merchant-deployed.json`。

入驻链路的下一依赖已明确：草稿保存需要续租platform临时媒体，提交需要绑定营业执照和相册。后续按merchant内部会话校验、platform商户媒体、入驻草稿/提交的顺序实施，不以跳过媒体所有权和状态校验的方式提前迁移。

### 2026-10-14 merchant内部权威会话（已实现）

新增`GET /internal/v1/merchants/session`及OpenFeign客户端，固定使用`merchant.session.verify`范围、Ed25519服务签名、请求与追踪上下文绑定和Redis nonce防重放。merchant从当前merchant会话和自有账号表计算最小权威摘要，只返回ID、角色、状态、可选门店ID与固定权限；不共享密码、手机号、Token、昵称或Entity。Gateway两种internal路径继续拒绝外部访问。

本地merchant 31项、clients 4项和相关基础组件测试通过；没有新增Flyway或依赖版本。提交`1b8be14`的merchant镜像已通过既有61项公开场景、实际OpenAPI与V3数据库回归。提交`5a5c6ed`的一次性探针通过真实Nacos/OpenFeign、最小visitor权限、注销即时失效以及Gateway两种internal路径隔离，且没有发布主机端口。

虚拟机10个容器健康，仍只有Gateway公开18080；merchant最近受限日志无ERROR。证据为`docs/verification/merchant-internal-feign.json`、更新后的五份merchant部署证据及`docs/openapi/merchant-deployed.json`。该节点之后platform临时媒体已实现，merchant入驻仍未实现。

### 2026-10-14 platform临时经营媒体（已实现）

三个单体公开接口已迁入platform，使用merchant签名Feign取得当前账号权威角色、状态和门店范围，使用AWS SDK for Java 2.55.14以标准S3协议访问SeaweedFS。上传先写对象再保存platform自有元数据并在数据库失败时补偿；删除先提交状态再删对象，失败保留重试标记；私有读取每次重新校验当前merchant会话。

隔离单体25项媒体场景已固化，覆盖图片规则、权限、跨账号隔离、读取响应头、删除幂等和会话撤销。媒体单元测试7项以及platform真实MySQL/HTTP/OpenAPI测试11项通过，OpenAPI三个operationId、Bearer声明与各接口响应集合已固定。提交`882b7b5`在VM执行同一组25项Gateway场景逐项相等，真实对象写入/读取和删除后404、platform元数据状态、merchant注销即时失效全部通过。

本轮没有新增Flyway；仅写`roamly_platform.business_media_asset`。VM 11个容器健康且只有Gateway公开18080，platform只读根文件系统、无主机端口且最近日志无ERROR/FATAL。证据见`docs/verification/business-media.json`、`platform-deployment.json`、`seaweedfs-deployment.json`和实际OpenAPI。申请媒体续租/绑定/快照、merchant公开入驻及头像两段式内部命令均已在后续子项完成VM验收。崩溃窗口自动收敛、头像公开编排、商品绑定、清理任务和公开商品媒体读取仍未完成，阶段10整体继续开发中。

### 2026-10-14 platform申请媒体内部命令（已实现）

新增草稿引用续租、申请绑定和有序媒体快照三个`/internal/v1/**`能力，以及只允许这三条路径的签名OpenFeign客户端。写命令使用platform既有`command_deduplication`；固定锁顺序、整组预校验、媒体修改和成功回执均在同一本地事务内。相同幂等键可安全重放，同键异载荷冲突，失败命令不留下回执或部分绑定。

platform 26项、clients 6项测试通过；真实MySQL/HTTP/OpenAPI 12项集成测试通过。实际OpenAPI已增加三条`ServiceIdentity`路径。提交`fb39fc0`已定向部署VM，使用merchant专用服务身份完成10项内网命令检查；原23项审计、16项审计接收和25项公开媒体回归继续通过。11个容器健康且只有Gateway公开18080，platform只读根文件系统、无主机端口，最近受限日志无实际`ERROR`/`FATAL`。公开merchant入驻接口、跨服务提交一致性和驳回重编辑规则尚未实现，阶段9与阶段10整体继续开发中。

### 2026-10-14 merchant公开入驻（已实现）

新增查询当前申请、保存完整草稿和幂等提交三条原公开接口。merchant继续独占申请与账号状态，platform继续独占媒体；草稿续租、提交绑定和展示快照均通过签名OpenFeign调用，不传播用户Bearer或`TX_XID`。字段、营业时间、地域类目、乐观锁、状态机和提交幂等规则保持单体结果。

隔离单体23项真实场景已固化，并在本地merchant进程连接VM独立MySQL、Redis、真实platform和Gateway媒体接口时逐项通过。merchant 39项测试、clients 6项测试、打包、服务边界、实际OpenAPI和Knife4j通过。提交`5d748f3`已按Git SHA定向部署VM，23项真实Gateway场景及认证、账号安全和地域回归通过；11个正式容器健康，仅Gateway公开18080，merchant只读、凭据文件0600且受限日志无异常或凭据标记。回滚至`1b8be14`再恢复`5d748f3`后，23项场景再次通过。

绑定成功后进程崩溃的自动收敛仍未实现，当前仅允许相同命令重试向前恢复；管理员审核建店和驳回后重编辑已由后续子项完成；崩溃窗口自动收敛仍未实现，因此阶段9与阶段10整体继续开发中。证据见`docs/verification/merchant-application.json`。

### 2026-10-14 管理端入驻申请只读查询（已实现）

隔离单体最初固化10项管理端列表与详情场景：登录域与审核权限、非法分页和时间范围、组合筛选、精确手机号筛选、空页、手机号脱敏、敏感详情、查看审计、缺失与非法ID。证据不保存Token、完整手机号、证件号、结算资料或媒体ID以外的敏感详情值。私有媒体及审批与驳回均已由后续独立子项实现。

merchant已实现列表与详情。当前管理员权限每次由identity同步校验，媒体由platform权威快照提供，敏感详情返回前由platform同步追加幂等审计；merchant只查询自有申请和地域类目表。44项merchant、8项clients测试通过，本地和VM Gateway执行23项公开入驻与10项管理端基线全部一致，实际OpenAPI保留两条原operationId。`b131b2b`定向部署后回滚`5d748f3`再恢复，业务行数、健康、路由行为和仅18080公开均保持，恢复后全量验收再次通过。本子项已实现；私有媒体及审批与驳回均已由后续子项实现。

### 2026-10-14 管理端入驻申请私有媒体读取（已实现）

隔离单体基线已扩展到17项，在既有列表与详情10项之外，覆盖媒体未认证、无审核权限、申请和媒体非法ID、申请不存在、媒体绑定到其他申请，以及成功字节、MIME、长度、私有缓存和内联文件名。证据只保存状态、错误码和响应性质，不保存Token、完整手机号、对象字节或敏感文件名。

merchant按identity权限、merchant申请存在性、platform媒体归属的顺序失败关闭；对象存储、桶和对象键仍只属于platform。merchant 47项、clients 8项测试通过，本地真实跨服务的23项公开入驻和17项管理端基线与单体逐项一致，实际OpenAPI新增原operationId和`image/*`响应。

`d35763d`已定向部署VM，17项管理端基线经Gateway逐项相等并读取真实已绑定对象。回滚`b131b2b`的实际OpenAPI确认新路径不存在，恢复后23项公开入驻和17项管理端全量复验通过；merchant业务行数、V3迁移、只读根文件系统、健康、受限日志和仅18080公开保持。本子项已实现，审批与驳回已由后续子项完成。

### 2026-10-14 platform申请私有媒体内部读取（已实现）

platform新增申请与媒体双重归属校验后的签名内部GET，只读取已绑定到该申请的营业执照或经营图，并从私有SeaweedFS S3返回二进制和受控响应头。客户端白名单按方法和精确动态路径限制，不传播外部Token、事务头或幂等键；Gateway根路径和`/api`兼容路径均必须返回404。

platform 7项媒体单元测试、clients 3项真实HTTP测试、platform 13项真实MySQL/HTTP/OpenAPI测试通过，实际OpenAPI已包含内部内容路径。`102eccb`已部署VM；真实签名GET、绑定归属、对象存储失败关闭、Gateway双路径隔离和既有全套回归通过。随后回滚`d9dfd7e`并恢复当前镜像，审计事实、幂等回执、数据库结构、服务健康及端口隔离保持。本内部能力标记已实现；实际已绑定对象的成功字节链路已由后续merchant公开管理端接口完成VM端到端验收。


## 2026-10-14 identity 管理员受控摘要（已实现）

为管理端入驻查询建立只读依赖：identity 新增服务身份专用管理员摘要，clients 增加最小 Feign DTO。摘要不接受 Bearer，允许展示已停用历史审核人；merchant 不读取 identity 数据库。后续商户审核身份以新keyId仅合并`identity.admin.verify`与`identity.admin.summary`，identity `21f56d9`及7项真实Nacos/OpenFeign检查、回滚恢复均通过。该内部能力已由管理端入驻列表与详情生产调用。


本子阶段提交：`884f3ac feat(identity): 提供受控管理员摘要`、`8ec8fc5 test(identity): 加入管理员摘要远程探针`、`3cd6810 fix(identity): 对齐摘要探针统一错误契约`。验收证据提交只归档实际运行结果与状态，不重建服务镜像。

## 2026-10-14 merchant 敏感申请查看审计前置能力（已实现）

platform 已在原内部审计入口加入商户专用 scope，并按调用方、动作和对象类型联合授权；反向跨域写入被拒绝。商户内部客户端拆分为 identity、media、audit 三套签名属性，部署凭据分别生成并保持不可变。客户端 8 项测试与 platform 13 项真实 MySQL/HTTP 测试通过，无 Flyway 或表结构变化。`d9dfd7e` 已部署，6项真实签名/SQL检查及跨版本回滚恢复后复验通过。该接收能力已实现；尚未由管理端详情接口触发生产审计，因此阶段 9 继续标记开发中。

## 2026-10-14 merchant 入驻审核 identity 最小范围（已实现）

真实本地联调确认旧商户身份仅有`identity.admin.summary`，调用管理员会话权威校验被identity以403拒绝。现使用新不可变keyId，并仅授予`identity.admin.verify`和`identity.admin.summary`；未复用平台或通用管理员验收凭据，也未改写旧私钥文件。identity `21f56d9`定向部署后，公开认证回归和7项Nacos/OpenFeign双范围检查通过；回滚`8ec8fc5`再恢复后账号数据及双范围检查继续通过。本前置子项已实现，商户管理端查询仍待正式服务部署。

## 2026-10-14 merchant 入驻批准/驳回审计前置（已实现）

platform 将商户申请审计白名单扩展为敏感查看、批准和驳回三种固定动作，对象仍固定为`MERCHANT_APPLICATION`；其他商户动作、身份域动作和交叉调用保持拒绝。本地真实MySQL/HTTP 13项测试、常规platform 28项、clients 8项和infrastructure 28项通过，其中常规测试按设计跳过需显式环境的20项集成用例。无OpenAPI、Flyway、依赖或账号范围变化。

`c51b3c8`已定向部署VM，7项真实签名/SQL检查及恢复后复验通过。跨版本回滚到`102eccb`时实际OpenAPI和509条审计事实保持，恢复当前镜像后原命令回执、23项查询、健康和仅Gateway公开18080继续通过。本前置能力标记已实现，并已由后续merchant批准/驳回公开接口投入调用。

## 2026-10-15 merchant 入驻批准/驳回（已实现）

两条原公开POST命令已实现本地版本：批准在platform媒体权威预检后以merchant本地事务完成唯一建店、申请决定和游客转租户；驳回原子保存规范化原因并把游客推进为REJECTED。事务提交后会话失效、platform审计和identity审核人摘要均可凭原命令重试补齐，不把远程调用纳入本地事务。

18项隔离单体、本地真实跨服务与VM Gateway结果相等，覆盖权限、校验、版本、幂等、相反决定、会话失效、根类目映射、数据库原子事实、两条审计及驳回后恢复草稿。merchant 55项测试及打包通过，实际VM OpenAPI包含两条POST。`6c3cd21`定向部署后回滚`d35763d`再恢复，旧版无审核路由但保留私有媒体路由，门店/申请/账号/审核终态计数、健康和仅Gateway 18080公开保持；恢复后完整套件再次通过。本审核子项已实现，阶段9继续标记开发中。

## 2026-10-15 platform商户头像两段式命令（已实现）

platform新增准备绑定新头像和提交后释放旧头像两个内部命令，并为头像路径增加独立`platform.media.merchant-avatar`范围。新头像绑定、旧头像状态转换和各自命令回执都只在platform本地事务内完成；merchant提交前旧头像保持`BOUND`，对象删除在释放事务提交后执行，失败保留数据库重试标记。

本地真实MySQL/HTTP/OpenAPI验证中platform 14项、clients 3项通过，覆盖新旧头像状态、相同命令重放、过期失败回滚、实际DTO和签名路径。服务身份使用版本化v2密钥，platform过渡期同时保留v1申请媒体公钥，不覆盖已有凭据文件。

`876ce7a`已定向部署VM，18项内网检查包含真实旧头像对象写入与释放后404、清理标记清空和Gateway隔离。随后回滚到`c51b3c8`并恢复当前镜像，实际OpenAPI、审计事实、命令回执、V2结构、健康和仅Gateway公开18080保持；恢复后18项检查再次通过。本platform前置能力标记已实现，并已由后续merchant公开头像编排使用；阶段9/10因各自剩余范围继续开发中。

## 2026-10-15 merchant公开头像编排（已实现）

隔离单体已固化22项真实头像样例。merchant新增原公开PUT、账号级Redis令牌锁、platform准备/释放编排、账号引用与`MerchantAvatarChanged` Outbox同事务提交，以及释放成功后的本地回执。重复已完成请求继续返回单体409；只有本地已提交但回执缺失时才重试释放。

merchant 67项测试通过，未新增Flyway或依赖。`76b88e7`已部署，22项公开头像场景与单体相等；实际OpenAPI包含原operationId、Bearer、字符串ID Schema及200/400/401/403/404/409/500/503响应。

准备后中断、本地提交后中断和两个并发替换的VM故障注入均收敛，Outbox、释放回执及platform媒体终态已核对；platform停机返回503且恢复后相同请求成功。回滚`6c3cd21`再恢复`76b88e7`后业务行数、V3、健康和端口隔离保持，恢复后故障探针再次通过。本头像子项标记“已实现”；后台无人重试恢复和merchant通用事件发布仍列入后续任务。

## 2026-10-15 merchant员工域（已实现）

隔离单体执行33项真实员工场景，覆盖租户权限、分页、邀请资格、六位凭证、60秒有效期、签发幂等与冲突、错误接受限流、接受绑定与重放、撤销、跨门店隔离、员工停用和会话失效。证据`docs/baseline/merchant-staff-samples.json`不包含手机号、Token或明文邀请凭证。

基线发现启用接口的单体现存500：MyBatis实体更新忽略三个`null`停用字段，数据库检查约束拒绝状态恢复。微服务用条件更新显式清空字段，保持“租户可重新启用本店员工”的既定规则。

微服务已实现六条公开路径及merchant本地事务。83项测试通过；连接VM真实MySQL/Redis运行33项场景时，32项与单体完全一致，启用从单体500修复为契约要求的200。实际OpenAPI、Knife4j、Bearer、必填幂等头、错误响应和DTO Schema通过。

`ae07246`已定向部署VM，完整merchant套件和员工33项场景经真实Gateway/Nacos通过，受限日志、只读根文件系统和仅Gateway 18080公开均通过。回滚到`76b88e7`确认员工路由不存在，再恢复`ae07246`后路由存在且受认证保护；业务行数、健康、V3和数据卷保持。本员工子项标记“已实现”，阶段9仍因门店治理与点评未完成而保持“开发中”。

## 2026-10-15 管理端门店治理（已实现）

四条原公开路径已完成源码和本地真实依赖对齐。列表按状态、城市、父子类目及门店/租户关键词在merchant库筛选，返回脱敏租户手机号和账号计数；详情通过identity最小摘要展示历史操作人。停用只影响当前活动账号，恢复只影响`SHOP_SUSPENSION`账号，门店和账号在单库事务中原子推进。

事务提交后注销受影响会话并用稳定键追加platform审计；精确重放会再次执行这些提交后动作，不重复修改门店或账号。92项merchant测试通过，本地进程连接VM MySQL、Redis、identity和platform的27项场景与单体完全一致，实际OpenAPI与Knife4j通过。没有新增Flyway或依赖。`e00d3e1`定向部署后完整merchant回归和27项场景通过；回滚`ae07246`确认旧版无路由并恢复当前镜像，业务计数、V3、健康、只读根文件系统和仅Gateway 18080公开保持，恢复后完整套件再次通过。本子项标记“已实现”；实时刷新继续列入阶段10。
## 2026-10-15 消费认证点评（已实现）

隔离单体MySQL/Redis已完成24项真实场景，覆盖四条公开路径、公开排序分页、门店状态、消费者认证、核销资格、最近券快照、唯一点评、输入校验、作者与可编辑标记、更新、逻辑删除和门店聚合。发现单体逻辑删除未实际清空正文，目标微服务将按既定删除语义显式修复NULL写入。

跨服务依赖已明确为identity消费者会话/摘要、trade最近核销券权威查询和platform点评媒体命令。trade最小资格查询的`baf3f3a`镜像已完成18项真实检查及首次部署恢复。identity的`94a1628`镜像合并merchant点评专用公钥后通过既有注册和22项账号安全回归；消费者专用探针使用真实Nacos/OpenFeign完成8项检查，管理员范围被拒绝，注销后会话即时失效，最小摘要仅含`id/nickName/icon`。trade与identity两个点评前置标记“已实现”。

platform镜像`555d1ad`已执行V3迁移和25项真实Gateway、identity、SeaweedFS、签名、幂等与MySQL检查：公开上传删除保持单体响应，内部准备/回滚/提交和替换清理收敛，旧对象实际删除，Gateway拒绝internal路径。原有审计、经营媒体和商户审计回归同步通过。回滚旧镜像`1ab903d`后全部媒体行与点评恢复状态逐行保持，恢复当前镜像后点评路径和实际OpenAPI恢复；数据库未降级、数据卷未删除。platform点评媒体前置标记“已实现”，merchant点评公开接口仍为“开发中”。

merchant本地已补齐点评专用客户端边界：消费者会话/摘要、trade消费资格和platform点评媒体使用三套配置与签名范围，原经营媒体客户端移除点评命令。新增真实HTTP检查验证会话Bearer与摘要隔离、字符串ID、最小DTO、媒体命令幂等规则、正文签名和503不重试；clients共14项通过，merchant及上游模块编译通过。此节点没有公开接口、DDL或VM运行变化，未执行远程部署；下一子项实现merchant点评实体、Mapper、本地事务及四条公开路径。

merchant本地现已实现四条公开点评路径、最小DTO/VO、事实与媒体关系Mapper、编排服务和本地短事务。创建保存trade返回的最近核销券ID快照；创建、更新和删除把点评、媒体ID关系、门店聚合和`ShopReviewChanged` Outbox原子提交，远程媒体准备与确认保持在本地事务外。V4只将`shop_review.content`改为可空，使逻辑删除能显式清除正文，并保持终身唯一点评约束。

本地回归为clients 14项、infrastructure 28项（7项需显式数据库环境而跳过）和merchant 103项全部通过；部署及场景脚本通过Python语法检查。修复镜像`c93e98a`已在真实VM完成V1到V4、实际OpenAPI和24项业务对齐，23项保持单体结果，删除正文按既定语义修复。

提交`7754bc2`后的首次部署在容器变更前由信任预检停止：identity当前发布使用包含merchant与platform调用方的后续合并信任文件，路径与merchant中间文件不同。部署脚本已改为解析Compose最终生效的信任JSON并逐项校验keyId、调用方和scope，避免以文件路径相等误判；该次尝试未运行V4或替换远程服务。

修正预检后，`45f40fc`镜像执行V4成功，但启动时确认MyBatis-Plus的默认`IdentifierGenerator`没有作为Spring Bean暴露，点评Service构造器无法装配。部署脚本在公开流量验证前自动恢复`e00d3e1`，旧镜像在V4数据库上健康；没有执行点评业务场景或删除数据。源码增加可覆盖的默认ID生成器条件Bean后，`c93e98a`启动和完整商户回归通过。非空媒体探针继续验证公开创建、两类提交窗口的同请求恢复、原eventId确认回执、platform停机503失败关闭、恢复后续办、旧媒体删除和最终删除清理；只有Gateway公开18080。消费认证点评和阶段9现标记“已实现”，无人值守恢复归阶段20，实时刷新归阶段10。

## 2026-10-15 platform消费者媒体公开读取（已实现）

发现微服务上传接口虽然保持单体返回的`/media/user/review/**`路径，但Gateway此前没有内容路由，真实请求返回404。源码现已增加固定六段GET路由和platform权威读取：临时/绑定媒体从私有SeaweedFS返回原字节，删除/未知媒体404，存储失败503；响应保持单体七天公开缓存并带`nosniff`。`/api`变体、额外段和非GET均拒绝，静态兼容路径不写入OpenAPI。

Gateway 3项和platform链路37项测试通过。Spring Cloud Gateway 5.0.3未使用的JSON转gRPC可选过滤器也已显式关闭，避免其装配未引入的非shaded gRPC Netty类；现有HTTP路由协议不变。platform镜像`3c41528`和Gateway镜像`74cd64e`已定向部署；真实Gateway完成上传、匿名原字节、响应头、删除后隐藏、错误路由和仅18080公开检查，既有platform全套回归通过。本子项标记已实现，阶段10仍因清理调度、其他通用媒体和实时连接保持开发中。

首次定向部署中，新platform镜像健康启动且公开内容检查已通过到后续签名回归节点；既有篡改探针因只改Base64URL末字符，在部分签名上仅改变未使用填充位，错误得到相同签名字节。部署脚本按规则恢复上一已验收镜像。探针已改为翻转解码后的实际签名字节再编码，保证无效签名测试确定生效；未删除卷或降级数据库。

platform复验已完整通过。首次Gateway更新在新镜像健康后被旧部署基线自动回滚：`/api/v1/cities`随着阶段9完成已由merchant正确返回200，脚本仍期待早期的缺失上游503。基线现要求已迁移城市路由200，并改用尚未迁移的product列表路由验证503；内部路径与未知路径404规则不变。

## 2026-10-15 管理端事件票据与SSE建连（已实现）

已实现原公开票据和SSE路径、identity按管理员ID权威复验、Redis数据库2的30秒票据与原子消费、无服务端超时的SSE注册及25秒心跳。票据不保存Bearer或权限快照；强制改密账号不能签发票据，停用账号即使已持有票据也不能连接。没有新增数据库结构。

本地identity真实依赖51项、platform真实依赖17项及相关模块回归通过。identity和platform镜像`1e83907`已定向部署；13项VM检查覆盖真实Gateway、Redis DB2与TTL、票据仅含管理员ID、单次消费、过期、停用后连接拒绝、OpenAPI、internal隔离和仅18080公开。本项标记“已实现”；RocketMQ消费、主动失效、管理员跨实例会话、业务刷新跨实例分发和merchant WebSocket由后续子项完成。证据见`docs/verification/admin-sse.json`。

## 2026-10-15 merchant审核与治理实时生产（已实现）

申请审核和门店治理现将`MERCHANT_REVIEWED`与业务修改写入同一merchant事务；稳定事件ID绑定聚合及原业务幂等键，精确重放不重复追加。独立RocketMQ生产账号仅可发布`roamly-realtime-event`，投递器只领取本服务该事件类型，网络发送不持有业务事务。21项定向测试、模块编译和Python配置检查通过。

merchant镜像`6888637`已定向部署，验收脚本`89dec61`执行14项VM检查：真实驳回、门店停用与恢复均产生正确SSE；业务重放不新增事件；Broker与NameServer停止期间门店恢复仍提交且Outbox保留原eventId，恢复后完成确认，platform Inbox仅一条并送达SSE。专用ACL正反权限、容器健康和仅Gateway 18080公开均通过。该子项标记“已实现”；跨实例扇出、连接主动失效和merchant WebSocket已由后续子项补齐，其他业务事件生产和XXL-JOB仍未实现。证据见`docs/verification/merchant-realtime.json`。

## 2026-10-15 管理员已连接SSE失效联动（已实现于本实例）

identity新增`AdminSessionInvalidated`本地Outbox事实，覆盖单体已有的注销、本人改密、角色变化、停用和密码重置断连时机；platform复用审计消费组与Inbox关闭本实例连接，重复消息继续补做断连。事件不包含Token、密码或权限快照，未新增公开接口、Flyway和业务表。

本地最终定向测试35项通过，此前完整回归为infrastructure 28项、clients 15项、identity 62项和platform 54项。`6d7a15e`实现生产与消费，`0fa189f`保留部署验收状态，首次identity部署因双构造器装配失败并自动回滚；`fb78f33`修复构造器选择后恢复健康。`8a4e8ae`加入真实验收脚本并将identity、platform按同一SHA定向部署。

VM的14项检查覆盖真实注销、仅显示名更新、角色变化、停用、强制重复投递，以及Broker与NameServer中断和恢复。中断期间停用事实和原Outbox事件仍提交；恢复后同一eventId确认，platform Inbox保持一条且原SSE连接关闭。密码修改和密码重置由本地事务测试覆盖。容器恢复健康且仍只有Gateway公开18080。本实例断连标记“已实现”；跨platform实例广播由后续签名Redis扇出补齐。证据见`docs/verification/admin-session-invalidation.json`。

## 2026-10-15 管理员会话跨实例Redis扇出（已实现）

保持RocketMQ集群消费与Inbox去重，在提交后使用带独立HMAC的Redis瞬时频道向所有存活实例扇出最小失效通知。密钥一次性生成、0600保存且不复用其他服务凭据；零订阅者或Redis发布失败触发原MQ消息重试，重复消息会再次扇出但不会新增Inbox。聚合编译、9项定向测试、platform相关57项测试通过；`03e1d03`部署后，`1d86fde`的14项双实例VM检查验证两个订阅者、伪造签名拒绝、真实注销关闭两个连接、Inbox仅一条、日志和端口隔离。临时副本已删除，主实例健康。Redis整体停机未直接注入，零订阅者失败由单元测试覆盖；业务刷新跨实例分发已由后续子项补齐。证据见`docs/verification/platform-session-fanout.json`。

## 2026-10-15 业务刷新跨实例Redis扇出（已实现）

实现`8756c55`保持RocketMQ集群消费与共享Inbox单条事实，提交后将六类原刷新结构发布到第二个HMAC频道；所有platform实例验签后按eventId保留10分钟本地去重，再按权限投递本实例SSE。重复MQ消息可补偿提交后未发布窗口，又不会向同一存活连接重复提示。15项定向测试、infrastructure 28项（7项跳过）、clients 15项、platform 60项（17项跳过）及聚合打包通过，未改变公开OpenAPI、Flyway或业务表。

platform镜像`8756c55`定向部署并通过既有完整回归。验收脚本`ab3eacc`经清理修正`008031a`后完成14项双实例VM检查：两个订阅者均存活，伪造签名被拒，两边收到相同大整数字符串ID与精确事件结构，FINANCE角色未收到无权事件，共享Inbox仅一行，重复MQ消息未在任一实例重复推送；受限日志不含Token或HMAC，临时副本已删除，主实例健康且仅Gateway公开18080。本子项标记“已实现”。Redis整体停机未直接注入；merchant WebSocket已由后续子项补齐，其他业务域生产、后台恢复与XXL-JOB仍未实现。证据见`docs/verification/platform-realtime-fanout.json`。

## 2026-10-15 merchant WebSocket（已实现）

platform迁移单体商户WebSocket握手、`CONNECTED`和`PING/PONG`协议，使用现有merchant签名Feign即时校验独立商户Token、`ACTIVE`状态与门店范围。刷新提示沿用已验签的跨实例Redis频道，本实例按shopId只投递对应商户连接；WebSocket不会推进订单、券或核销状态。Gateway新增非OpenAPI的精确升级路由，同时保留`/api`兼容入口。Spring WebSocket 7.0.9依赖树、Gateway 4项、platform 65项（17项跳过）、infrastructure 28项（7项跳过）、clients 15项及聚合打包通过；无OpenAPI、Flyway或业务表变化。

`b0bd1f0`实现、`7b880d4`验收工具和部署证据、`f5360dd`代理关闭语义修正、`0585be9`独立Inbox游标修正后，platform与Gateway以`7b880d4`镜像定向部署并完成既有回归。最终17项VM检查覆盖两个兼容路径、协议帧、无Token和停用账号、双实例同店投递、异店隔离、精确事件结构、重复去重、Inbox单行、受限日志和端口隔离。临时副本已删除，正式容器健康且仅Gateway公开18080。本子项标记“已实现”。既有连接不会因账号后续停用主动关闭，与单体握手期校验保持一致；任何业务命令仍必须同步读取权威状态。证据见`docs/verification/merchant-websocket.json`。

## 2026-10-15 platform媒体XXL-JOB清理（已实现）

已按单体状态机实现经营媒体与消费者媒体两类有限批量清理：过期临时行先用条件更新推进为已删除，对象删除在事务外执行，成功后清空重试标记，失败继续保留并汇总失败数。任务入口固定为`platformMediaCleanup`，不新增Spring定时线程；绑定媒体、点评恢复状态和业务归属均不被改写。platform V4新增经营媒体全局清理索引，消费者媒体复用既有索引。3项清理定向测试、infrastructure 28项（7项跳过）、clients 15项、platform 68项（17项跳过）、依赖树和聚合打包通过，无OpenAPI变化；V4已在真实独立库前向执行并核对索引。

XXL-JOB从预置3.2.0更新至官方当前3.4.2。Boot 4.0.8下实际解析Spring Context 7.0.9、Netty HTTP 4.2.17.Final、Gson 2.13.2和Groovy 5.0.8。调度中心、共享令牌、执行器注册、真实S3删除失败重试、重复触发及容器重建均已完成VM验收。

提交`32e6e2b`已按固定摘要在VM构建并部署3.4.2 Admin。独立`roamly_xxl_job`系统库8张表、Java 21、非root、只读根文件系统、0600凭据、无主机端口和容器重建后持久化均通过；仍仅Gateway公开18080。Admin基础设施标记“已实现”。platform镜像`02ac3d9`已完成V4与执行器注册；验收脚本提交`a0ba398`执行14项检查，确认两类过期媒体及真实对象删除、SeaweedFS中断时任务失败与标记保留、恢复后补偿、重复触发空批次、调度持续启用、容器健康、日志凭据隔离和仅Gateway 18080公开。媒体清理子项标记“已实现”；阶段20因其他任务与观测栈仍保持“开发中”。证据见`docs/verification/platform-media-cleanup.json`与`xxl-job-deployment.json`，详细边界见`docs/XXL_JOB_ALIGNMENT.md`。

首次platform执行器部署已健康执行V4，但点评媒体回归仍把最高Flyway版本写死为V3，合法V4被误判并触发自动恢复上一镜像。旧镜像在仅新增索引的V4数据库上继续健康，未删除数据或回退迁移。探针改为明确要求V4后重新部署成功，既有媒体、审计和实时链路回归通过。

首次远程尝试在镜像构建前置检查中发现第二阶段基础镜像参数声明位于首个`FROM`之后，Docker不会把该参数带入全局阶段；构建立即失败，未创建Admin容器或修改既有服务与数据卷。提交`32e6e2b`把参数移到首个`FROM`之前，后续构建、容器重建和持久化复验均已通过。

## 2026-10-15 identity审计Outbox XXL-JOB任务（已实现）

identity新增`roamly-identity`执行器、`identityAuditDelivery`任务和有限批量投递服务；任务继续复用原审计与会话失效发布器、数据库租约、稳定eventId、RocketMQ确认和失败可用时间。发布器只增加供调度观测的空队列、已确认、保留待重试结果，不改变事件信封、Topic、ACL、业务事务或公开接口。启用XXL-JOB时原每秒`@Scheduled`不创建，避免双调度。

本地定向12项及identity与上游完整70项测试通过，23项真实环境测试按设计跳过；依赖树确认XXL-JOB 3.4.2、Spring Context 7.0.9、Netty HTTP 4.2.17.Final和Gson 2.13.2无混版。identity镜像`07931f0`已定向部署并通过原注册、会话撤销与账号安全回归。

13项VM检查覆盖内网执行器注册、5秒串行任务、任务停用时事件保持`PENDING/attempts=0`且无新任务日志、任务启用后确认、Broker中断返回失败、原eventId保留、恢复后同事件确认及Broker查询、任务持续启用、容器健康、受限日志和仅Gateway 18080公开。该子项标记“已实现”；其他服务任务与完整观测仍使阶段20保持“开发中”。证据见`docs/verification/identity-xxl-job.json`。

## 2026-10-19 merchant实时Outbox XXL-JOB任务（已实现）

merchant新增`roamly-merchant`执行器、`merchantRealtimeDelivery`任务与有限批量服务。任务继续复用既有实时发布器及其Outbox租约、稳定eventId、RocketMQ确认和5秒失败重试；发布器新增空队列、已确认和保留待重试三种结果，调度中心可据此记录失败。启用XXL-JOB时旧本地`@Scheduled`不创建，避免双调度。

本地10项定向测试通过，覆盖Broker接受后确认、发送失败与租约失效保留、20条批次上限，以及本地调度与XXL-JOB互斥装配。除用户现有未提交的`AdminShopGovernanceControllerTest`新增断言外，其余merchant 117项测试通过；依赖树和打包通过。执行器使用独立0600环境文件和内网`9997`端口，无新增主机端口。

merchant镜像`dc3f0b0`已完成全部既有公开业务回归。验收脚本`0adf6f8`执行15项VM检查：停用任务后新治理事件保持`PENDING/attempts=0`且无任务日志；启用后原事件确认并由platform Inbox只消费一次；Broker中断时门店恢复仍提交，任务返回失败且同一Outbox行保留，恢复后attempts从1增至3并确认，原eventId可在Broker查询。任务保持启用，参与容器健康，受限日志无凭据，仍只有Gateway公开18080。本子项标记“已实现”；无公开OpenAPI、Flyway、业务表或事件契约变化，阶段20因其他恢复任务和完整观测栈继续“开发中”。证据见`docs/verification/merchant-xxl-job.json`。

## 2026-10-19 merchant点评媒体后台恢复（已实现）

merchant新增`merchantReviewMediaRecovery`任务和有限恢复服务，只读取超过30秒且没有本地成功回执的每个点评最新`ShopReviewChanged`。任务查询platform权威操作状态：`PREPARED`使用原事件派生幂等键确认，`COMMITTED`补写本地回执；点评ID、operationId、媒体顺序或状态不一致时保留并向调度中心报告失败。旧事件不会覆盖更新操作，也不修改点评、媒体关系或门店聚合事实。

9项定向测试通过，覆盖后台独立追踪上下文、准备状态向前确认、已确认状态补回执、依赖失败保留和快照不匹配拒绝。没有新增依赖、公开OpenAPI或Flyway。

镜像`90e1330`先通过全部既有merchant公开业务回归，再由提交`e05a38f`及修正`88ef525`执行15项VM检查：任务停用时准备状态不推进；启用后原eventId完成platform确认且本地只有一条回执；platform停机时任务返回失败、绑定保持`PREPARED`且无成功回执；恢复后同一事件推进为`COMMITTED`，旧媒体删除、新媒体绑定，公开点评查询一致。参与容器健康，受限日志无凭据，仍只有Gateway公开18080。当前镜像另复跑15项merchant实时Outbox Broker故障检查通过。本子项标记“已实现”，阶段20因入驻提交窗口自动恢复和完整观测栈尚未完成而继续“开发中”。证据见`docs/verification/merchant-review-media-xxl-job.json`与`docs/verification/merchant-xxl-job.json`。

## 2026-10-19 merchant入驻提交窗口后台恢复（已实现）

公开提交现在会在platform绑定前以独立短事务保存提交意图，正常路径把申请、账号状态与成功回执原子提交。`merchantApplicationSubmissionRecovery`只读取超过30秒的每申请最新意图，锁定merchant事实并重新核对草稿版本、账号状态和有序媒体集合；匹配时复用稳定platform幂等键向前完成，事实变化时取消旧意图，依赖失败时保留重试。该设计覆盖调用前退出、远端成功后本地回滚以及503结果未知三类窗口，同时保持原公开接口、状态机和幂等冲突结果。

15项定向测试通过，覆盖公开提交意图/回执、503保留、后台独立追踪、匹配草稿完成、已提交补回执、草稿变化取消、platform失败保留和XXL-JOB条件装配。没有新增公开OpenAPI、依赖、Flyway或数据库对象。

镜像`40ee4d0`通过全部既有merchant公开回归后，提交`17a767d`执行14项VM检查：platform已绑定而merchant仍为`DRAFT`时，任务使用原稳定幂等键自动把申请与账号推进为`PENDING`并写一条回执；公开接口用相同幂等键重放仍返回原结果。platform停机时任务失败，草稿和回执保持不变；恢复后同一意图完成。当前镜像又复跑点评媒体15项与实时Outbox 15项故障检查，参与容器健康、受限日志无凭据且仅Gateway公开18080。本子项标记“已实现”；阶段20因完整观测栈尚未完成而继续“开发中”。证据见`docs/verification/merchant-application-recovery-xxl-job.json`。

## 2026-10-19 Prometheus指标基础（已实现）

当前五个运行服务已加入Boot BOM管理的Micrometer Prometheus Registry 1.16.7，并把管理端点统一隔离到容器内9090；业务端和公开接口不变。Prometheus 3.14.0配置、两条基础规则和定向部署脚本已经加入，计划使用固定镜像摘要、非root、只读根文件系统、7天持久卷且不发布主机端口。本地Gateway 4项、identity 70项、merchant 131项（排除工作区既有未提交断言）、platform 68项、trade 2项、clients 15项与infrastructure 28项通过；聚合打包、依赖树、Java健康探针和Python/YAML检查通过。完整测试中唯一失败来自工作区既有未提交的`AdminShopGovernanceControllerTest`，其新断言期望400而当前实现返回200，本提交不修改或暂存该文件。VM五目标采集仍待执行，因此本子项和阶段20继续标记“开发中”。

首次镜像下载因网络提前结束停止，重试复用缓存后成功；随后非root `promtool`在配置校验阶段发现发布目录为0700而拒绝读取。两次均发生在Prometheus容器创建前，五个业务容器未受影响。监控发布目录只包含公开配置和Compose，修正为0755、文件保持0644；业务发布目录与凭据权限不变。部署脚本同时要求每个已验收服务SHA是当前提交祖先，且两者之间服务源码、根POM和健康探针没有变化，脚本修正不触发无意义的业务镜像重建。

配置校验随后通过，但Prometheus 3.14.0把`--web.enable-lifecycle`定义为无值布尔开关，不接受`=false`，进程以参数错误退出，脚本已停止失败容器。生命周期API默认关闭，因此部署参数删除该开关并在证据中显式记录`lifecycleApiEnabled=false`；此次失败没有启动监听、抓取业务服务或修改业务数据卷。

参数修正后Prometheus健康启动，目标API已确认五个目标均为`UP`。附加证据步骤使用镜像内BusyBox `wget`直接读取完整指标正文时失败，脚本再次停止Prometheus；采集端没有失败。证据检查改为通过Prometheus查询API读取`count by (application) (jvm_info)`，同时证明时序已入库、JVM指标存在且应用标签正确，避免让验收依赖容器内简化下载工具处理大响应。

最终以`7352504`部署Prometheus 3.14.0固定摘要，复用`845eebc`的五个已验收服务镜像。五目标全部`UP`，JVM应用标签和两条告警规则运行时装载均由查询API确认；外部健康与指标路径都是404，Prometheus没有主机端口，非root、只读根文件系统、7天持久卷和唯一Gateway 18080约束通过。五个服务原有真实业务回归也在指标镜像部署前完成；随后重新执行identity投递13项、platform媒体清理14项、merchant实时15项、点评恢复15项和入驻恢复14项，故障注入后的最终Prometheus复验仍为五目标`UP`。本指标子项标记“已实现”；Alertmanager通知、Loki、Tempo、OpenTelemetry和其他尚未迁移服务的指标接入继续留在阶段20。

## 2026-10-19 Grafana内网运行总览（已实现）

选择当前受支持主线Grafana OSS 13.2.2，新增不可编辑的`Roamly Prometheus`数据源及文件预置运行总览。八个面板覆盖健康目标、活动告警、抓取耗时、HTTP请求率、5xx比例、P95延迟、JVM堆占用和目标状态，未引入高基数业务标识或敏感标签。容器固定为内网3000、非root、只读根文件系统和独立SQLite持久卷；匿名访问与注册关闭，管理凭据只在VM以0600文件保存。

最终以`59af6c3`部署官方13.2.2固定摘要。API确认SQLite健康、固定Prometheus数据源、八面板及八条查询；统一查询接口执行PromQL返回五个健康服务。写入验证注释后强制重建容器仍可读取，随后回滚`7b03a3c`再恢复当前SHA，健康和仪表盘两端均为200。容器用户472、只读根文件系统、无主机端口，最终日志无错误且仍只有Gateway公开18080。首次凭据变量、已移除的旧健康/代理接口、运行中CLI插件状态和默认插件后台更新四个差异均已修正并分提交保留；没有删除卷或重启业务服务。后续`7462007`增加固定Loki数据源并通过统一接口返回真实日志帧。本子项标记“已实现”，证据见`docs/verification/grafana-deployment.json`；阶段20因外部告警通知和分布式追踪未完成继续“开发中”。

## 2026-10-19 Alertmanager内网路由（已实现）

选择官方当前稳定Alertmanager 0.34.1，新增内网单实例、120小时独立卷和按`alertname + job`分组的路由；Prometheus配置新增固定Alertmanager目标和其指标抓取。容器要求非root、只读根文件系统且无主机端口。当前接收器没有任何外部集成，因此不能声称人工通知已送达。

提交`27760b1`使用官方0.34.1固定摘要完成VM部署。`amtool`配置、Prometheus活动连接、六个抓取目标、合成告警活动状态、验证静默跨强制重建和测试告警恢复均通过。回滚到上一Prometheus配置并停止新组件时五个应用目标仍健康且活动Alertmanager为零；恢复后等待完整抓取周期，六目标和一个活动Alertmanager恢复。最终Prometheus、Alertmanager和Grafana均健康且无错误日志，Alertmanager非root、只读、无主机端口，仍只有Gateway公开18080。本路由子项标记“已实现”；证据明确`notificationIntegrationConfigured=false`，阶段20因外部通知和分布式追踪未完成继续“开发中”。

## 2026-10-19 Loki与Alloy集中日志（已实现）

选用官方当前稳定Loki 3.7.8与Alloy 1.20.1。新增TSDB v13文件系统存储、168小时保留、Compose项目过滤、低基数标签、采集器/后端自身日志排除，以及Authorization、密码、Token、Secret和AccessKey类值的写入前替换。Grafana增加不可编辑的内网Loki数据源。

部署脚本要求两个官方镜像固定不可变摘要和非root用户，配置先经镜像自身校验；运行时验证真实标记采集、合成敏感值替换、Loki停机期间Alloy重试、两个容器强制重建后的日志保留、Docker socket只读挂载、Grafana统一查询和唯一Gateway 18080。源码和配置已完成，VM验收尚未执行，因此本子项和阶段20继续标记“开发中”。

首次部署在创建容器前发现Alloy 1.20.1官方镜像没有声明默认用户，安全检查主动终止，既有容器未变化。镜像内置`alloy`用户为UID/GID 473且同一镜像以`473:473`执行版本命令通过；部署改为显式固定该非root身份，动态追加Docker socket组，并只在启动前用一次性初始化容器修正Alloy专用状态卷所有权。Loki与Alloy镜像不依赖内置HTTP客户端，运行就绪由现有内网Prometheus容器访问其健康端点确认。

第二次部署中Loki 3.7.8配置校验通过，Alloy在创建容器前仅因格式检查返回非零。配置内容未放宽，直接使用1.20.1镜像自带`alloy fmt -w`生成规范格式；既有服务和数据卷未变化。

首次实际启动后，两个进程均正常运行，但验收使用的BusyBox `wget`把Docker服务名解析到宿主代理的保留地址，未能读取Loki就绪端点；脚本超时后定向停止两个新容器。受限日志同时显示Alloy首次发现长期运行容器时回放了超过Loki 7天保留及乱序窗口的旧日志。修正后验收通过Docker inspect取得当前内网IP，并以Loki版本端点和Alloy就绪端点判断可运行状态；采集管道先丢弃超过1小时的首次旧记录，后续仍依赖持久化位置连续读取。该取舍只放弃引入集中日志前的历史容器缓存，不影响上线后的新日志。

修正后的运行流程已通过真实采集、脱敏、Loki中断恢复和强制重建，最终日志门禁识别出Loki单节点每次启动最初约1秒内的`empty ring`与内部调度器连接建立竞态。随后版本、查询和写入均成功，未持续报错。验收改为在全部功能检查通过后等待15秒稳定窗口，只检查最后10秒运行日志；停止过程中预期的`context canceled`也不计入稳定运行错误。Alloy状态卷由脚本预创建并声明为Compose外部卷，避免所有权初始化后的归属警告；不删除或替换已有卷。

最终以`7462007`部署官方固定摘要：Loki运行用户10001，Alloy显式运行用户473:473，两者只读根文件系统、无主机端口；Docker socket只读。真实标记采集、合成敏感值替换、Loki中断恢复、强制重建持久化和稳定窗口零错误通过；回滚至上一已验证SHA后原日志仍可查，再恢复当前SHA通过。Grafana 13.2.2新增`roamly-loki`不可编辑数据源，统一查询接口返回日志帧；原Prometheus六目标和八面板总览保持正常，只有Gateway公开18080。本子项标记“已实现”，阶段20仍因外部通知与分布式追踪未完成而保持“开发中”。生产高可用、对象存储、断电恢复和异机备份未验证。

## 2026-10-19 Tempo与Alloy OTLP接收基础（已实现）

选用官方当前稳定Tempo 3.1.0单体模式，新增本地WAL/块存储和独立`tempo-data`卷；Alloy 1.20.1新增内网OTLP gRPC/HTTP接收、批处理与Tempo导出。部署脚本将使用合成无敏感属性Trace验证Alloy接收、Tempo存储查询、容器重建持久化、非root/只读和唯一Gateway 18080。当前源码与配置已完成，VM验收尚未执行；五个Java服务埋点和跨组件上下文传播明确未实现。

首次镜像配置预检发现Tempo 3.1.0的`-config.verify`是显式布尔值参数，省略值只输出帮助并返回失败；未创建Tempo或修改Alloy。部署脚本改用`-config.verify=true`，不放宽配置校验。

首次端到端运行已经证明合成Trace可经Alloy写入Tempo，并在Tempo强制重建后继续查询；最终稳定日志门禁发现Tempo 3.1.0把空闲后端任务队列的`no jobs found`和空任务响应持续记为错误，因此脚本按失败处理并停止Tempo，没有误报完成。该行为已由官方问题与修复确认；当前稳定镜像尚未包含修复，配置改用官方`backend_scheduler.job_timeout`长轮询项设为24小时，后续仍需重新执行完整验收，且不会忽略其他错误。

最终以`dae4361`使用Tempo 3.1.0固定摘要完成VM验收：合成Trace经Alloy内网OTLP HTTP接收和gRPC导出后可查询，Tempo强制重建后仍保留；回退到上一已验证SHA并恢复当前SHA后同一Trace继续可查。稳定窗口运行错误为零，Tempo运行用户10001:10001、只读根文件系统、无主机端口；Gateway公开城市接口200、internal路径404且仅18080公开。Grafana预置`roamly-tempo`不可编辑数据源，代理搜索返回合成Trace，同时Prometheus六目标、Loki日志查询和原仪表盘保持正常。本接收基础标记“已实现”，证据见`docs/verification/tempo-deployment.json`与`grafana-deployment.json`；Java服务埋点、跨组件上下文传播、生产高可用和对象存储未实现，因此阶段20继续“开发中”。

## 2026-10-19 Gateway到merchant HTTP链路（已实现）

Gateway与merchant新增Boot 4官方OpenTelemetry starter，部署配置固定服务名、测试环境、Alloy内网OTLP HTTP端点、W3C传播和100%测试采样；starter附带的OTLP指标及日志导出显式关闭。依赖树解析Micrometer Tracing 1.6.7和OpenTelemetry SDK 1.55.0；infrastructure 28项（7项环境跳过）、clients 15项、Gateway 4项、merchant 133项测试与两模块聚合打包通过。目标VM验收是在不改变公开城市响应的前提下，由调用方提供一个采样Trace ID，并在Tempo中同时看到Gateway和merchant资源Span；identity、platform、trade、Feign、RocketMQ和XXL-JOB传播不在本子项完成范围。

首次以`0a38d0b`部署后，两服务全部原业务回归通过，但指定Trace ID在90秒内没有写入Tempo，验证脚本按失败处理且未生成证据。运行配置和Alloy/Tempo均健康；修正部署配置为Boot 4原生`management.opentelemetry.tracing.export.otlp.endpoint`环境映射，并显式启用全局及OTLP Trace导出，避免依赖通用OTEL环境变量映射的启动时序。该修正仍需重新部署验证。

第二次以`4766736`部署时，Gateway通过，merchant全部业务场景通过后由严格日志门禁发现OTLP exporter触发`NoSuchMethodError`，脚本自动回滚merchant到`0a38d0b`。依赖树确认OpenTelemetry exporter的OkHttp 5.2.1要求Okio 3.16.1，而RocketMQ 5.3.1的直接传递依赖选择了Okio 3.4.0；父POM现显式对齐3.16.1。依赖树、RocketMQ transport 6项、infrastructure 28项（7项环境跳过）、clients 15项、Gateway 4项、merchant 133项和聚合打包均已通过，待重新部署验证真实OTLP导出。

最终以`e278a40`重新部署Gateway与merchant，全部既有部署回归、健康检查和严格日志门禁通过。公开城市接口响应与原基线一致，指定W3C Trace ID在Tempo中保持不变，并同时查询到两个服务共4个Span；未捕获业务响应正文，受限属性为空，Prometheus六目标正常，Gateway、merchant、Alloy和Tempo运行错误为零，主机仍只发布18080。本子项标记“已实现”，证据见`docs/verification/http-tracing.json`；其他服务与Feign、RocketMQ、XXL-JOB上下文传播不在本子项范围。

## 2026-10-19 Gateway到platform再到identity的Feign链路（已实现）

identity和platform接入与首批相同的Boot OpenTelemetry starter、内网OTLP HTTP、W3C和测试100%采样；公共内部客户端加入Cloud BOM管理的Feign Micrometer 13.6.1，仅在服务具备ObservationRegistry时启用。依赖树确认OpenTelemetry 1.55.0、Okio 3.16.1和Feign Micrometer 13.6.1；infrastructure 29项（7项环境跳过）、clients 15项、identity 70项（23项环境跳过）、platform 68项（17项环境跳过）及聚合打包通过。VM公开管理员审计查询已验证三服务同Trace及Gateway→platform、platform→identity父子关系。

首次VM部署时identity业务回归通过，platform在等待identity审计Outbox清空时超时并按脚本自动恢复上一已验证镜像。RocketMQ容器和服务网络健康，Outbox仍保留原eventId持续重试；受限日志确认直接原因为`MQClientException`。identity重试日志继续补充根原因类和RocketMQ响应码，不输出异常消息、载荷或凭据，用于定向诊断后继续部署。

响应码14最终确认是VM磁盘93%触发Broker写保护。只清理Docker构建缓存和非活动发布的可重建JAR副本，全部镜像、Compose、当前/最近发布和数据卷保留；磁盘降至75%，5条保留事件按原eventId自动确认。第二次platform部署暴露Feign观测层会在签名拦截器之后重建父Span ID，接收方因此拒绝旧签名。服务证明调整为绑定Trace ID与采样标志并允许同一Trace内父Span变化；其他身份、路径、Token、事务、幂等键和正文仍完整签名，需完成本地与VM回归后才能标记实现。

审计、商户审计、经营媒体、点评媒体和trade内部查询的Python部署探针已同步相同Trace规范化；发出的`traceparent`和全部业务断言保持不变。脚本语法及Trace ID、采样标志篡改拒绝断言通过，platform重新部署和完整回归已完成。

协调部署时发现merchant与trade应用JAR仍嵌入旧版共享基础包；干净打包并更新四个运行服务后，identity注册/会话、trade消费资格、merchant全部公开域和platform审计/媒体回归均通过。最终`d0215f8`的公开审计查询在Tempo返回Gateway、platform、identity共10个Span和两条服务父子边；响应基线、敏感属性空集、Prometheus六目标、运行错误门禁和唯一18080端口均通过。证据见`docs/verification/feign-tracing.json`；RocketMQ、XXL-JOB和trade Trace仍未实现。

五个Java部署入口已增加应用JAR内嵌本地模块的一致性门禁，比较归一化后的归档内容并忽略ZIP时间戳与Manifest。旧`roamly-api`、`roamly-infrastructure`或`roamly-clients`会在上传前失败，避免当前Git SHA误标旧字节码。当前identity、platform、merchant与trade产物通过，Gateway旧本地产物按预期被拦截；本门禁未部署服务、未改OpenAPI、Flyway或业务数据。

## 2026-10-19 identity到platform的RocketMQ消息链路（已实现）

共享RocketMQ传输层新增基于Boot BOM OpenTelemetry API的W3C用户属性注入；identity审计发布器使用应用OpenTelemetry实例创建publish roamly-domain-event PRODUCER Span，platform审计消费者提取上下文并创建process roamly-domain-event CONSUMER Span。既有兼容构造器保持无追踪模式，因此merchant实时发布及其他消息链路不会被误标为已接入。

本地infrastructure、identity和platform聚合测试通过，覆盖W3C注入提取、发送确认、重试以及原有业务回归。实现提交完成干净打包并定向部署identity与platform，以真实管理员登录联合验证Outbox、Broker、Inbox、审计事实、Tempo父子边、敏感属性、Prometheus和端口隔离。原HTTP请求跨持久化Outbox连续仍未实现；XXL-JOB和其他业务消息传播也未实现。

首次RocketMQ Trace VM验收未通过：identity事件已由Broker确认，platform消费者因既有生产者身份不一致抛出BusinessException并按原策略重试，脚本未生成成功证据且清理了管理员夹具。根因是消费者传入roamly-identity-audit，而后续审计白名单只接受roamly-identity；修复复用已验证的事件生产者常量，并补充真正执行Inbox副作用的单元测试。完成修复部署后还需恢复本次窗口内已确认但未落审计事实的有效消息。


最终以9a246c9部署identity与platform，完整原业务回归通过。故障窗口8条有效审计消息由受限死信重放工具按原eventId恢复，逐条验证一条Inbox和一条不可变事实；新事件和强制重复投递也保持去重。真实管理员登录在Tempo返回identity的publish roamly-domain-event与platform的process roamly-domain-event父子Span，敏感属性、测试夹具和凭据均未进入Trace，Prometheus目标全部UP、相关组件无运行错误且仍只有Gateway公开18080。本子项标记已实现；原HTTP请求跨持久化Outbox连续、其他业务消息、XXL-JOB和trade传播未实现。

## 2026-10-19 XXL-JOB任务Trace（已实现）

五个现有XXL-JOB处理器已接入统一OpenTelemetry根Span。任务成功、业务报告失败和异常路径由基础组件统一结束Span，且只写固定调度系统与处理器名。XXL-JOB 3.4.2没有向Bean处理器传入W3C上下文，所以当前设计不宣称Admin到执行器传播。受影响模块完整测试通过，未改业务、接口、调度定义、数据库或事件信封。

identity、platform、merchant以`286c8b1`定向部署并通过既有业务回归。五个处理器的成功根Span均可从Tempo查询；SeaweedFS停止时platform媒体任务返回500并产生错误状态，存储恢复后任务返回200、媒体与对象状态收敛，测试夹具清理完成。受限属性与凭据为空，Prometheus六目标、五个相关组件运行错误和唯一18080端口通过。本子项标记“已实现”，证据见`docs/verification/xxl-job-tracing.json`。

## 2026-10-19 merchant到trade内部HTTP链路（已实现）

trade加入Boot官方OpenTelemetry starter和与其他运行服务一致的测试环境OTLP/W3C配置。消费资格接口、签名、Redis防重放、MySQL查询、OpenAPI和Flyway保持不变。依赖树确认Boot 4.0.8、Micrometer Tracing 1.6.7和OpenTelemetry 1.55.0，基础设施32项（7项环境跳过）及trade 2项测试、干净聚合打包和内嵌模块完整性通过。

VM运行`6297da3`的trade镜像并通过原消费资格18项回归。真实无核销资格点评仍返回`REVIEW_REQUIRES_REDEEMED_VOUCHER` 403且未写点评事实；Tempo返回14个Span及Gateway→merchant、merchant→identity、merchant→trade父子边。受限属性和凭据未捕获，Prometheus六目标为`UP`，相关组件运行错误为零且仍只有Gateway公开18080。本子项标记“已实现”，证据见`docs/verification/trade-tracing.json`。

## 2026-10-19 merchant实时RocketMQ链路（已实现）

merchant实时发布器接入既有Trace感知RocketMQ传输，platform实时消费者按消息W3C属性创建消费Span。业务审核、Outbox、Broker确认、Inbox、Redis扇出、SSE、重试和死信语义保持不变。基础设施32项（7项环境跳过）、clients 15项、merchant 133项和platform 68项（17项环境跳过）通过，干净聚合打包与应用JAR内嵌模块完整性通过。

VM运行`5b87acb`的merchant和platform并通过各自既有全量回归。真实申请驳回保持`REJECTED`版本2，Outbox一次确认且platform Inbox恰好一条；Tempo返回任务根Span、发布Span和消费Span共5个，并存在merchant→platform父子边。受限属性、测试夹具和凭据未捕获，Prometheus六目标、相关组件运行错误和唯一18080端口通过，测试商户业务行已清理，认证审计夹具按既有不可变事实规则保留。本子项标记“已实现”，证据见`docs/verification/merchant-rocketmq-tracing.json`。

## 2026-10-19 content分区目录与关注（已实现）

content由纯迁移占位模块进入首个可运行切片，目标为两条公开分区查询和两条消费者分区关注命令。实现复用V1表结构并通过identity最小会话接口取得当前用户，不访问其他服务数据库。分区动态等其余content路径继续未实现。本地聚合测试、依赖树和干净打包通过；`8871033`已完成真实V1至V3迁移、5条字典、Gateway/Nacos、实际OpenAPI、并发关注、重复取消、identity暂停故障、停用分区隐藏、回退`700d5fc`再恢复当前镜像、容器隔离及端口门禁。证据见`docs/verification/content-sections.json`。Prometheus以`e8c0c79`完成定向更新，六个应用目标与Alertmanager全部`UP`，content JVM标签、规则、公开Actuator和唯一18080端口通过；Gateway→content→identity父子链路随后也已独立验收。分区动态等其余路径继续未实现。

Prometheus首次定向更新在远程变更前被版本门禁停止：旧逻辑对每个服务都比较全部服务目录，新增content因此把未变化的Gateway误判为过期。门禁已收窄为共享构建入口与各服务自身目录；仍会拒绝真正存在未部署源码差异的服务。

content三服务Trace验收使用真实消费者会话请求空关注分区列表，不写content事实。VM以`a2d1809`验证原`200/OK`空列表、Gateway→content与content→identity父子边、三个服务10个Span、敏感属性空集、七个Prometheus目标、五个相关组件错误为零和唯一18080端口；测试账号已清理。证据见`docs/verification/content-tracing.json`，本链路标记“已实现”。

## 2026-10-19 content用户关注（已实现）

已迁移关注、取消关注、关注状态和共同关注4个接口。实现只写content的`follow`表，数据库关系作为权威事实；当前用户由identity会话确认，共同关注只向identity读取三字段摘要且不传播Bearer。关注和取消保持单体幂等结果，单体允许的自关注与未预校验目标行为不额外收紧。身份服务凭据升级为并列v2键，最小授权会话校验与摘要读取，并保留v1公钥供已验证镜像回退。infrastructure 32项（7项环境跳过）、clients 15项和content 13项测试及五模块package通过。

VM最终运行`6865a59`，并发唯一关系、共同关注摘要、单体目标行为、重复取消、400/401、identity中断503、8项实际OpenAPI与完整夹具清理通过；上一`8871033`镜像回退和当前恢复均成功，没有删除或重建数据卷。恢复后新镜像三服务Trace、七个Prometheus目标、相关日志和唯一18080端口复验通过。本子项标记“已实现”，证据见`docs/verification/content-sections.json`、`content-tracing.json`和`docs/openapi/content-deployed.json`。

首次部署已完成新镜像构建与定向启动，随后在实际OpenAPI组件检查处停止：新增泛型响应后Springdoc未自动注册`SectionVO`。脚本按设计恢复上一已验证`8871033`镜像，identity和content健康且公开5分区不变。OpenAPI配置改为显式注册全部公开DTO Schema，业务接口、数据库和权限规则未改变，后续重新验收通过。

## 2026-10-19 content动态点赞（已实现）

content已加入动态点赞、取消点赞和点赞用户分页3个公开接口。本地实现只写`post`与`post_like`，通过唯一键和同一本地事务保持关系与`liked_count`一致；身份会话及用户摘要继续由identity提供，远程调用不占用本地事务。公开列表保留无Token访问、无效Token拒绝、升序分页和已注销用户占位。本地infrastructure 32项（7项环境跳过）、clients 15项、content 20项测试和五模块package通过。VM镜像`d9dd1a4`通过真实并发、identity停机恢复、11项实际OpenAPI、数据库关系与计数、夹具清理、旧镜像回退再恢复、只读根和端口隔离；恢复后跨三服务Trace、七个监控目标和运行日志复验通过。本切片标记“已实现”，完整content域仍为“开发中”。

## 2026-10-19 content评论点赞（已实现）

评论点赞与取消点赞2接口复用V1评论事实表和唯一关系键。远程会话校验位于本地事务外，评论行锁、关系写入与冗余计数更新在同一本地事务执行；重复操作不重复计数，隐藏和已删除状态保持单体错误语义。本地content测试增至26项；VM镜像`97ef766`通过真实并发、identity停机恢复、13项实际OpenAPI、数据库关系与计数、状态错误、夹具清理及上一镜像回退恢复。恢复后的Trace、七个监控目标和日志复验通过，本子项标记“已实现”。

## 2026-10-19 content评论主流程（已实现）

根评论创建/列表、回复创建/列表和作者删除5接口已完成。content以本地事务维护`post.comment_count`和根评论`reply_count/author_replied`，identity会话与摘要调用不占用数据库事务；HOT/LATEST游标、同值偏移、回复预览、删除占位、作者权限和原错误状态保持单体规则。统一异常处理补齐请求体校验400，避免空白或超长正文误报500。content 38项、infrastructure 32项（7项环境跳过）和clients 15项测试通过；无Flyway和依赖变化。

首次VM执行在删除动态作者回复时发现MySQL 8.4错误1093，脚本清理夹具并恢复上一已验证content镜像。根因是单体的`UPDATE post_comment`语句同时从该表子查询；处理调整为在同一事务、根评论计数更新已取得写锁后执行统计与条件更新，保持作者参与结果和失败回滚不变，后续完整复验通过。

修复后以`3061e7f`完成49项VM检查，18个实际OpenAPI操作、真实层级和计数、HOT/LATEST与回复游标、两条预览、作者权限、删除占位、错误状态、identity故障无写入、夹具清理、上一镜像回滚和当前恢复全部通过。恢复后3服务10个Span、七个Prometheus目标、五个相关组件零运行错误、只读根和唯一18080端口通过。本子项标记“已实现”，证据见`content-sections.json`、`content-tracing.json`和`content-deployed.json`；完整content域仍因动态发布、详情、列表、媒体与Feed未实现而保持“开发中”。

首次执行已取得真实200空列表，但脚本把项目统一成功码`OK`误写为`SUCCESS`，因此在查询Tempo前按失败停止并通过`finally`清理账号。断言已按实际公开契约修正，链路仍待重新执行。

## 2026-10-19 content动态删除（已实现）

本切片只迁移`DELETE /v1/posts/{postId}`。实现先从identity取得当前消费者，再在content短事务中锁定正常动态、校验作者并把状态条件更新为`2`；媒体、点赞、评论与计数继续保留。单体的未登录、非作者、不存在或已删除、重复删除以及状态冲突语义保持不变。当前本地实现与测试已加入，待实际OpenAPI、真实MySQL、identity故障无写入、历史关系保留及旧镜像回滚验收。

首次VM执行已通过业务和数据库场景，但旧镜像回滚断言仍以此前新增的评论路径识别版本；上一已验证镜像本身已有该路径，因此脚本误报失败并恢复上一镜像。版本识别随后改为本阶段新增的动态删除路径，未改变业务代码、数据或容器边界。

修正后以`3d5ed03`完成55项VM检查：19个实际OpenAPI操作、作者与非作者权限、`status=2`、重复删除、媒体/点赞/评论和计数保留、identity停机无写入、夹具清理、上一`3061e7f`镜像回滚和当前恢复均通过。恢复后Gateway→content→identity共10个Span，七个Prometheus目标UP、五个相关组件运行错误为零、只读根和唯一18080端口通过。本子项标记“已实现”，完整content域仍因动态发布、更新、详情、列表、媒体与Feed未实现而保持“开发中”。

## 2026-10-19 platform动态媒体摘要（已实现）

为动态详情增加content专用的`POST /internal/v1/post-media/summaries`最小查询契约。platform按请求ID顺序读取`media_asset`并只返回字符串ID、相对路径、MIME和宽高；缺失历史引用按单体组装规则跳过。接口使用独立`platform.media.post-read`范围，禁止外部Bearer、全局事务和幂等命令头，不读取对象内容或改变媒体状态。本地infrastructure 32项（7项环境跳过）、clients 17项、platform 71项（18项环境跳过）及五模块clean package通过。

首次VM部署在platform业务断言前因虚拟机磁盘占用93%触发RocketMQ磁盘保护，5条identity审计事件保留待重试；只清理Docker构建缓存和未被容器引用的旧镜像，保留各服务最近三版和全部运行镜像，未触碰数据卷。磁盘降至45%后原eventId全部自动确认。第二次部署发现仓库OpenAPI快照尚未包含新内部接口，脚本恢复上一镜像；随后从候选镜像真实`/v3/api-docs`导出并确认只新增目标路径与两个Schema。

最终platform镜像`c662572`通过原23项审计行为、完整既有媒体回归和动态媒体摘要8项专项检查。专用签名、真实MySQL、顺序、缺失引用跳过、字符串ID最小DTO、参数校验、无签名与跨范围拒绝、Gateway内部路径404和夹具清理均通过。上一`5b87acb`镜像回退及当前恢复保持1066条审计、159条媒体资产、82条点评恢复状态和幂等回执，数据库保持V4。恢复后merchant与独立发布的platform经RocketMQ形成3个父子Span，七个Prometheus目标UP、相关组件运行错误为零且仅Gateway公开18080。本子项标记“已实现”；content动态详情当前只等待详情组装。

## 2026-10-19 merchant动态门店摘要（已实现）

为content动态详情增加`GET /internal/v1/shops/{shopId}/content-summary`最小查询契约。merchant直接读取自有`shop`并返回字符串ID、名称、分类ID、首张图片、地址和评分；不按门店状态过滤，缺失门店明确404。接口使用独立`merchant.shop.content-read`范围，不携带外部Bearer、Seata上下文或幂等命令头，不写业务数据。基础设施32项（7项按环境跳过）、clients 19项、merchant 137项及五模块干净构建通过。

最终merchant镜像`23cc061`通过完整既有领域回归和8项门店摘要专项检查：独立content身份、关闭门店读取、最小字符串ID DTO、首图规则、缺失与溢出错误、无签名和跨范围拒绝、Gateway内部路径404及夹具清理均已验证；实际OpenAPI包含目标路径、`ServiceIdentity`和全部错误响应。回退至上一`5b87acb`镜像并恢复当前镜像后，业务行数、健康状态、V4数据库和仅Gateway公开18080均保持不变；恢复后8项专项检查再次通过，merchant到platform的RocketMQ父子追踪也已恢复。本子项标记“已实现”，content动态详情组装仍未实现。

## 2026-10-19 content动态详情（已实现）

已加入公开`GET /v1/posts/{postId}`及完整响应模型。content只读自有动态、历史分区、媒体关系、点赞和关注事实，再以三种独立身份读取identity作者摘要、platform媒体摘要和merchant门店摘要；所有远程读取均在本地事务外。实现保持正常状态可见、字符串ID、历史分区与关闭门店展示、缺失媒体跳过、缺失门店为空、注销作者占位、匿名/登录标记和作者编辑权限。当前本地编译与模块回归已通过，真实四库、下游中断、实际OpenAPI、旧镜像回退和跨四服务链路尚未验收，故仅标记“开发中”。

首次VM启动严格失败并自动恢复上一版content。启动日志确认新增的platform和merchant OpenFeign接口未加入content应用的显式客户端清单，导致详情服务无法装配；已补齐两个客户端注册，不改变业务规则、数据库或服务身份配置，待重新构建部署验收。

修复镜像已通过启动、既有content回归、动态详情四库行为和三类下游中断恢复检查，随后在旧镜像回滚识别处停止：上一版对尚未实现的GET动态详情路径返回统一500，而脚本沿用了404假设。部署异常处理已恢复上一验证镜像；回滚断言现按隔离VM实际基线校正，不放宽新接口的业务或错误验收。

最终`810653b`镜像完成66项真实检查：20项实际OpenAPI、Knife4j、V1/V2/V3、匿名和两类登录视角、停用历史分区、关闭及缺失门店、有序媒体与缺失引用、注销作者占位、400/401/404/503、identity/platform/merchant中断恢复、只读事实、四库夹具清理、上一`3d5ed03`镜像回退和当前恢复均通过。随后真实详情请求形成五服务11个Span，包含Gateway→content和content→identity/platform/merchant四条父子边，敏感属性为空。本子项标记“已实现”，完整content域仍因动态发布、更新、列表、媒体上传与Feed未实现而保持“开发中”。


## 2026-10-20 content动态更新（已实现）

已从单体固化完整更新规则并完成实现：identity最小城市资料、merchant权威位置解析、platform动态媒体四段式恢复协议、content本地短事务与Outbox、公开PUT DTO和OpenAPI均已接入。干净聚合测试通过32/22/71/139/71/51项，其中基础设施7项、identity 23项、platform 18项按环境跳过。

VM先后定向部署identity、merchant、platform V5和content。platform完成11项动态媒体专项检查；content最终镜像`cda9180`完成76项整体检查，其中10项动态更新检查覆盖普通与探店完整替换、真实媒体、提交窗口恢复、旧媒体删除、故障关闭和四库清理。实际OpenAPI为21个公开操作，正文最小长度与运行时校验一致。上一`c586b52`镜像回退及当前恢复通过，dev02重启后参与服务恢复健康且仅Gateway公开18080。本子项标记“已实现”；自动后台恢复和专项Trace归阶段20。证据见`docs/verification/content-post-update.json`、`content-sections.json`、`platform-post-media.json`及四服务部署证据。

## 2026-10-21 content动态发布（已实现）

已从单体控制器、DTO、服务和测试固化并实现`POST /v1/posts`：消费者认证、201字符串ID、无公开幂等键，普通/探店位置规则、标题和正文归一、最多9个有序唯一媒体均保持。实现复用identity内容资料、merchant发布位置及platform V5媒体协议，content显式分配全局Long ID后以本地短事务写动态、媒体关系与创建Outbox，提交后确认platform；关注流由已提交事件异步承载。

本地相关聚合109项和控制器专项5项通过。VM最终`8511388`镜像完成84项整体检查，其中8项发布专项覆盖真实四库、创建Outbox、确认回执、有序媒体、权限、故障关闭和清理；实际OpenAPI为22项，503说明与运行时依赖一致。上一`31eb7f6`镜像回滚、当前恢复、容器隔离与唯一18080端口通过。本子项标记“已实现”，证据见`content-post-create.json`、`content-sections.json`与`content-deployed.json`。

## 2026-10-21 content分区动态列表（已实现）

已实现公开`GET /v1/sections/{sectionId}/posts`的LATEST/HOT游标、城市隔离、可选消费者会话、媒体批量摘要、点赞/关注状态和热门评论卡片。content只读自有八张业务表；作者摘要、媒体摘要和城市有效性分别由identity、platform和merchant权威接口提供，远程读取不进入数据库事务。新增4项列表相关测试并更新控制器契约后，content共60项测试零失败；无依赖和Flyway变化。

首次VM验证在未知城市场景严格失败并自动恢复上一content镜像。根因是发帖位置查询会按单体规则回退默认城市，不适合作为列表筛选权威判断。merchant已增加专用只读城市接口和`merchant.city.content-read`范围，content改为调用该接口；旧服务身份继续受信以支持回滚。本地infrastructure 32项（7项环境跳过）、clients 23项、merchant 141项和content 60项通过。

最终`bb48e9b`的merchant与content镜像完成真实验收。content共94项检查，列表专项11项覆盖两类排序与游标、四库卡片、可选认证、错误契约、三类下游中断恢复和只读清理；实际OpenAPI为23项。content回退`8511388`及merchant回退`3cf503f`后均恢复当前镜像，业务数据、健康状态、受保护内部路径和唯一18080端口保持。本子项标记“已实现”，阶段11仍因用户/门店列表及推荐/关注Feed保持“开发中”。

## 2026-10-21 content用户动态列表（已实现）

已实现公开用户动态页和当前用户动态页，保持单体页码、正常状态过滤、稳定倒序和卡片字段。identity负责用户存在性和会话，content只读自身事实，platform只提供媒体摘要；跨分区卡片按本页分区批量组装。无DDL、依赖或消息变化，本地infrastructure 32项（7项环境跳过）、clients 23项、content 63项通过。

VM最终`27b2d7a`完成104项整体检查，用户列表10项专项覆盖公开与本人页、分页过滤、卡片标记、错误契约、identity/platform中断恢复和三库清理；实际OpenAPI为25项。上一`bb48e9b`镜像回退确认新路由缺失，当前镜像恢复、只读根和唯一18080端口通过。本子项标记“已实现”，阶段11还剩门店动态列表及推荐/关注Feed。

## 2026-10-21 content门店动态列表（已实现）

已实现公开门店动态列表及merchant活动门店权威接口，保持单体的活动状态、探店/正常状态过滤、稳定时间游标和完整卡片语义。历史详情摘要仍可读取停用门店；列表权威接口只返回活动门店ID并沿用专用服务身份范围。无DDL、依赖或消息变化，本地infrastructure 32项（7项环境跳过）、clients 24项、merchant 143项、content 66项通过。

merchant`0593884`完成完整回归与11项内容权威检查；content`711b045`完成114项整体和10项门店列表专项检查，实际OpenAPI为26项。四库卡片、活动/停用语义、时间游标、错误契约、三个下游中断恢复、内部路由隔离、上一`27b2d7a`镜像回退和当前镜像恢复均通过。本子项标记“已实现”，阶段11仅剩推荐/关注Feed。

## 2026-10-21 content推荐与关注Feed（已实现）

两条Feed保持单体行为：推荐流执行城市硬过滤、真实定位覆盖城市及区县120/100软加权；关注流要求当前消费者并直接读取content关注事实。两者都使用稳定游标、同值offset和既有完整卡片组装。本地infrastructure 32项（7项环境跳过）、clients 24项、content 73项通过，无迁移和依赖变化。

VM最终镜像`561421f`完成124项整体及10项Feed专项检查，实际OpenAPI增至28项。真实MySQL城市/状态筛选、两类同值游标、区县软加权、部分坐标兼容、关注作者筛选、登录卡片、错误语义、merchant/identity/platform故障恢复和三库清理均通过；回退`711b045`确认Feed路由不存在，恢复当前镜像后健康、只读根和唯一18080端口通过。两条接口与阶段11标记“已实现”。

## 2026-10-22 product商品媒体公开读取（已实现）

已实现匿名`GET /v1/voucher-products/{productId}/media/{mediaId}/content`。product只判断自有商品审核状态，platform权威校验媒体绑定归属与用途并从私有SeaweedFS读取对象；服务调用使用独立`platform.media.product-read`范围。公开下架、售罄和销售时间不改变单体的已审核媒体可见性，错误媒体统一隐藏为404。

源码提交`26dbfb2`及后续验收修复完成本地32/27/73/16项相关测试。VM提交`33c1a87`完成12组检查：真实对象字节与响应头、状态和归属规则、签名及跨范围拒绝、内部路径隔离、双服务OpenAPI、platform/SeaweedFS故障恢复、夹具清理、上一版本回滚和当前恢复均通过。故障注入发现并修正Feign 5秒读取超时早于S3 10秒总超时的问题，最终12秒专用读取超时可保持`OBJECT_STORAGE_UNAVAILABLE`错误码。product/platform均为只读根且无主机端口，仅Gateway发布18080。阶段12因管理、审核、补贴、库存、销量及交易内部能力未迁移而继续开发中。

## 2026-10-22 product商户商品只读管理（已实现）

已本地实现`GET /v1/merchant/voucher-products`和`GET /v1/merchant/voucher-products/{productId}`。product通过merchant权威会话实时校验ACTIVE门店及TENANT/MANAGER角色，保持门店隔离、状态/券型/关键词筛选、更新时间与ID倒序分页、跨店隐藏和字符串ID；七张商品事实表仍只由product读取。商品媒体摘要改由platform使用现有`platform.media.product-read`专用身份校验绑定、商品归属和用途，并按商品历史引用顺序返回。

本地infrastructure 32项（7项环境跳过）、clients 28项、platform 75项（18项环境跳过）和product 26项通过，相关编译通过；未新增DDL或Flyway。首次VM真实查询发现product缺少MyBatis-Plus分页拦截器，导致`size`未下推数据库；已补入3.5.17同版本JSqlParser分页模块和MySQL分页拦截器，依赖树确认JSqlParser 5.2且无同库多版本。

最终`90e01ed`完成14组真实检查：角色和账号状态、门店隔离、筛选与真实分页、完整商品事实、有序媒体摘要、跨店隐藏、部署OpenAPI、内部路径隔离、merchant/platform中断恢复、V1/V2不变、三库夹具清理、上一版本回滚、当前恢复和容器端口隔离均通过。product/platform使用当前镜像，merchant仅加载新增最小权限信任且保持已验证镜像；三个服务均只读根、无主机端口，唯一公开端口仍为Gateway 18080。两个商户GET接口标记“已实现”，阶段12继续“开发中”。

## 2026-10-22 product商户空草稿创建（已实现）

已完成公开POST、四类券型DTO、merchant权威门店与角色校验、product本地事务写草稿和审计Outbox、受限RocketMQ发布器及platform通用审计消费适配。空草稿响应不调用platform媒体服务，远程调用不会进入或尾随本地写事务。本地商品14项、platform消息7项和聚合编译通过，非法券型保持单体400；专用ACL已在VM通过。

最终`18890c6`完成13组VM检查，覆盖权限、校验、四券型精确默认值、无公开幂等、商品与Outbox原子事实、Broker发布、platform Inbox与审计事实、相同eventId去重、Broker中断恢复、platform不可用隔离、实际OpenAPI、V1/V2、夹具清理、上一镜像回滚、当前恢复、只读根和唯一Gateway 18080端口。部署前两次真实启动分别暴露发布器与事件仓库存在多构造器却未显式选择运行构造器，均自动恢复旧镜像；修复后完整验收通过。本接口和商品审计链路标记“已实现”，阶段12继续“开发中”。证据见`docs/verification/product-draft-create.json`。

## 2026-10-22 product商品编辑媒体前置（已实现）

已本地实现platform V6团购商品媒体恢复表、准备/提交/回滚/状态查询命令、product签名客户端和`platform.media.product-write`独立范围。协议在远程媒体准备与product本地事务之间保存可恢复快照，不把对象存储或内部HTTP放入数据库事务。本地infrastructure 32项（7项环境跳过）、clients 29项和platform 78项（19项环境跳过）通过。VM已完成V6前向迁移、9项专项和完整platform回归；上一`18890c6`镜像在V6数据库上健康回退，恢复`499847a`后新路由、只读根和唯一Gateway 18080端口正常。本前置标记“已实现”，公开PUT与product本地事务仍保持“开发中”。

## 2026-10-22 product商户商品完整快照编辑（已实现）

已实现公开PUT、完整DTO、单体校验规则、product七表完整覆盖事务、`MERCHANT_VOUCHER_DRAFT_UPDATED`审计Outbox和媒体提交恢复凭据。编排固定为platform准备、product短事务、platform确认；远程失败不进入本地事务，相同账号和请求指纹可恢复本地已提交后的不确定媒体确认。本地infrastructure 32项（7项环境跳过）、clients 29项、platform 78项（19项环境跳过）和product 41项测试与聚合编译通过。

VM提交`a229c5d`完成11组真实检查，覆盖权限、跨店隐藏、REJECTED恢复DRAFT、平台补贴保留、七表事实、媒体提交恢复、Outbox与platform Inbox、已完成重放409、无写入冲突、platform故障关闭、实际OpenAPI、内部路由隔离、Flyway版本、夹具清理、上一镜像回滚与当前恢复、只读根及唯一Gateway 18080。公开PUT标记“已实现”，阶段12因删除、复制、提交审核、上下架、管理员审核、库存、销量和交易快照仍未完成而继续“开发中”。证据见`docs/verification/product-draft-update.json`。

## 2026-10-22 product商户提交审核（已实现）

已实现公开POST、版本DTO、幂等键校验、单体完整性规则、DRAFT到PENDING状态事务、库存重置、提交幂等事实和`MERCHANT_VOUCHER_SUBMITTED`审计Outbox。同键同指纹重放返回原PENDING事实，异键、异指纹、状态或版本冲突保持409。定向24项及完整聚合32/29/78/50项测试通过，其中基础设施7项、platform 19项按环境跳过。

VM镜像`80282de`完成12组检查，覆盖真实权限和门店隔离、完整性与版本无写入、同键并发、确定性重放和冲突、事务提交后的platform响应故障恢复、RocketMQ Inbox与审计恰好一次、实际OpenAPI、内部路径隔离、迁移历史、夹具清理、跨版本回滚恢复和容器边界。本接口标记“已实现”，阶段12因删除/复制/上下架、管理员审核、补贴、库存、销量和交易快照仍未完成而继续“开发中”。删除接口需等待trade下单互斥机制，避免跨库先查后删的并发订单窗口。证据见`docs/verification/product-submission.json`。

## 2026-10-22 product平台补贴治理（已实现）

管理端平台补贴命令已完成：identity权威权限校验、product行锁与版本条件更新、商家和平台补贴合计约束、管理员审计Outbox均纳入本切片。没有DDL、跨库SQL或历史订单回写。本地infrastructure 32项（7项环境跳过）、clients 29项、platform 79项（19项环境跳过）和product 58项通过。

`a58d346`已定向部署identity、product和platform，12组VM检查验证权限、校验、补贴边界、设置与取消、并发、identity故障关闭、RocketMQ Inbox与审计恰好一次、实际OpenAPI、V1/V2和V6、夹具清理、回滚恢复、只读根及唯一Gateway 18080。该接口标记“已实现”，阶段12继续“开发中”。

## 2026-10-22 product管理端商品审核查询（已实现）

已完成两条管理员只读接口、响应VO、identity权限编排、product查询组合及merchant批量最小快照。跨服务列表读取从单体逐行关联改为一次最多100个门店ID的签名批量GET，查询串本身纳入Ed25519证明；商品、门店、商户账号和媒体仍由各自服务权威读取。单体筛选、排序、分页、缺失关联兼容、有效销售状态和响应空字段已按 `61530c8` 对齐。

本地完整聚合回归通过infrastructure 32项（7项环境跳过）、clients 30项、merchant 147项和product 65项。首次VM运行因停用门店夹具缺少V4要求的停用时间与原因而被数据库约束拒绝，脚本自动恢复上一健康镜像；修正后提交`b365938`完成14组检查，覆盖真实权限、筛选排序分页、有效销售状态、完整三库详情和媒体、参数错误、三类下游故障恢复、GET只读、实际OpenAPI/Knife4j、非目标UI关闭、Gateway隔离、迁移历史、夹具清理、上一merchant/product版本回滚和当前恢复、只读根及唯一18080端口。两条接口标记“已实现”，阶段12因其余商品命令和交易能力继续“开发中”。证据见`docs/verification/product-admin-review-read.json`。

## 2026-10-22 product管理端商品审核决策（已实现）

已本地完成审核通过与驳回接口、DTO/VO、identity权限及历史管理员摘要编排、product行锁事务、单体指纹幂等、审核审计Outbox和platform动作白名单。商品状态与审计在product单库原子提交，内部HTTP及RocketMQ发送均在事务外；审核通过继续保持单体实际的空销售状态，不自动上架。product专用服务身份升级为v2，只增加结果展示所需的`identity.admin.summary`范围。

本地infrastructure 32项（7项环境跳过）、clients 30项、platform 79项（19项环境跳过）和product 74项通过。VM提交`c0453a5`完成13组检查，覆盖真实Gateway权限和校验、陈旧版本无写入、通过/驳回数据库事实、历史审核人重放、冲突和相反决策并发、identity故障关闭、RocketMQ Inbox与审计恰好一次、实际OpenAPI/Knife4j、内部路径隔离、Flyway、夹具清理、上一版本回滚、当前恢复、只读根及唯一Gateway 18080。两条接口标记“已实现”，阶段12状态不变；证据见`docs/verification/product-review-decision.json`。

## 2026-10-22 product商户商品下架（已实现）

已完成`POST /v1/merchant/voucher-products/{productId}/off-sale`的本地实现。product实时校验merchant权威会话，在本地短事务锁定当前门店商品，仅允许审核通过且销售状态为空、ON_SALE或SCHEDULED的商品下架；版本、状态、跨店隐藏、原因trim、同键同请求重放和其他终态冲突保持单体结果。下架事实与`MERCHANT_VOUCHER_OFF_SALE`审计Outbox同事务提交，platform只接受MERCHANT/VOUCHER_PRODUCT的固定动作。

单体源码把64位基础摘要继续拼接动作和原因，却写入`char(64)`字段；微服务对完整单体语义串再做SHA-256，仅改变内部指纹存储格式，保留同键同请求重放和异请求冲突结果，并保证最长500字原因可落库。定向27项、完整product 83项及相关基础模块测试通过。首次VM运行确认product签名身份正确，但merchant当前信任配置缺少对应公钥，权威会话按设计以401拒绝且商品无写入；部署编排随后在保留merchant已验证镜像的同时装载合并后的最小公钥信任。验收SQL也改为用JSON类型区分null与字符串`null`，并核对platform最终审计列语义。

正式VM提交`7dd94ea`完成14组检查：权限与校验、状态机、幂等和同键并发、merchant故障关闭、platform故障期间本地提交、RocketMQ恢复及Inbox/审计恰好一次、实际OpenAPI/Knife4j、Gateway隔离、Flyway、夹具清理、三服务旧版本回滚和当前恢复、只读根及唯一Gateway端口均通过。共创建并清理10个商品夹具、核对5个审计事件；最终三个服务健康，product和platform运行本提交SHA镜像，merchant复用已验证镜像及新信任配置。接口标记“已实现”，未验证断电、多Broker故障切换和TLS。证据见`docs/verification/product-off-sale.json`。

## 2026-10-23 product商户草稿删除（已实现）

已完成`DELETE /v1/merchant/voucher-products/{productId}`本地实现和OpenAPI源码契约。product继续使用merchant实时权威会话与门店范围，新增到trade的最小只读签名客户端；trade只返回订单存在性并按调用方与单一scope隔离，依赖不可用时删除失败关闭。只有从未提交且没有订单的DRAFT可删除，其他状态、跨店隐藏及错误码保持单体结果。

platform既有券媒体协议以空目标集合准备并确认旧媒体释放；product本地事务删除六张子表和主表，同时保存删除审计Outbox和恢复凭据。媒体响应不确定时保留凭据供同一删除操作恢复，成功后清除，使普通重复调用继续返回404。未新增Flyway。单体基线10项、clients 31项、trade 4项、platform 79项（19项环境跳过）、product 89项及服务边界检查通过。

最终`7bf2c29`定向部署product、trade和platform并完成12组VM检查：真实权限、状态、订单权威、两类依赖故障关闭和恢复、七表删除、媒体确认、审计恰好一次、实际OpenAPI、迁移历史、夹具清理、旧版本回滚、当前恢复和端口隔离均通过。首次成功路径发现发布清单使用只读`product-media-v1`，已恢复`product-media-v2`读写身份和platform合并信任后复验。接口标记“已实现”；媒体提交响应丢失只完成本地自动化验证，断电、多Broker故障切换和TLS未验证。证据见`docs/verification/product-delete.json`。

## 2026-10-23 product交易权威前置（已实现）

已完成购买快照、库存预占、库存返还、销量确认的源码契约和严格签名客户端。写命令复用product既有去重表，与商品条件更新共享本地事务；不把门店状态或用户历史购买量移入product。完整本地回归为infrastructure 32项（7项环境跳过）、clients 33项和product 103项。

VM最终提交`e3d49ce`完成12组检查：真实签名与nonce重放、最小快照、库存售罄和恢复、销量、幂等冲突、失败无写入、双请求并发、MySQL回执、OpenAPI/Knife4j、Gateway隔离、V2、夹具清理、旧版本回滚、当前恢复和容器边界均通过。首次启动装配失败与第二次MySQL无符号下溢均自动回滚，修复后复验通过。能力标记“已实现”，但trade公开下单和Seata全局事务仍未开始；单体没有商户上架公开动作，阶段12不新增上架接口。

## 2026-10-23 trade订单确认只读切片（已实现）

阶段14从无副作用的订单确认开始。trade新增原公开路径、请求和响应模型，使用消费者Bearer校验identity会话，以专用签名分别读取product购买快照和merchant门店营业确认，再从trade自有订单与用户券汇总仍占用限购的历史数量。价格、补贴、实付、库存范围和15分钟支付窗口保持单体算法；远程调用不放进数据库或Seata事务。

merchant新增仅向`roamly-trade`开放的`merchant.shop.trade-read`范围，返回最小`shopId`确认；clients新增严格方法、路径、请求上下文和无Bearer/无TX_XID约束的`ShopTradeClient`。本地完整相关回归为infrastructure 32项（7项环境跳过）、clients 34项、merchant 149项和trade 11项。

VM提交`7415933`完成11组检查：真实消费者会话、三项权威读取、金额和15分钟窗口、活动订单计入且退款券订单排除的历史限购、400/401/404/409、确认前后零写入、实际OpenAPI/Knife4j、Gateway内部隔离、identity/product/merchant逐一停机503与恢复、trade V2、夹具清理、旧版本回滚及当前恢复、只读根和唯一Gateway 18080。订单确认接口标记“已实现”；正式下单与库存预占已在后续子项实现，阶段14继续等待延迟关单。证据见`docs/verification/trade-order-confirmation.json`。

## 2026-10-23 trade正式下单（已实现）

新增公开订单创建、用户商品Redisson锁、用户级幂等查询、商品版本化库存预占、不可变金额与标题快照、15分钟待支付订单及带XID的`OrderCreated` Outbox。trade是唯一编排方；消费者、门店和商品权威校验位于事务前，product库存与trade订单/Outbox处于Seata短全局事务，消息发送位于事务外。相同键同请求返回原订单，异请求冲突；product命令继续由独立服务身份签名并额外绑定XID。

本地完整聚合回归通过infrastructure 32项（7项环境跳过）、clients 34项、product 105项和trade 27项；依赖树确认Seata Client 2.5.0与Redisson 3.52.0单版本。未新增业务库Flyway，product/trade仍复用V2的`undo_log`、Outbox和命令去重表。

首轮VM部署确认Seata AT不接受命令去重SQL对复合主键列的无变化赋值，改为非键列无变化更新后本地全量回归通过。第二轮进入product分支注册后发现官方协调库`lock_table.pk(36)`无法保存三列复合主键生成的锁键；独立、固定校验值的协调库兼容迁移将`pk`扩为ASCII 512、`row_key`扩为ASCII 1024，并在执行前拒绝任何活动事务。

最终提交`f929d2c`完成11组VM检查：真实Seata提交、trade SQL故障跨库回滚、不同用户末库存并发单赢家、幂等重放与冲突、正式限购、Seata停机失败关闭、undo与协调器清理、实际OpenAPI/Knife4j、两库V2、夹具清理、旧镜像回滚和当前恢复、只读根及唯一18080端口。缺少幂等头与单体一致返回400/`INVALID_PARAMETER`。正式下单切片标记“已实现”，阶段14仍因15分钟延迟关单与30秒扫描补偿未实现而保持“开发中”。证据见`docs/verification/trade-order-create.json`。

## 2026-10-23 测试虚拟机异常重启恢复（已实现）

Docker命名卷均保留；损坏的BuildKit元数据与MySQL原始数据目录已归档。九个业务库和两个Seata探针库通过MySQL 8.4.11只读强制恢复导出并导入新恢复卷，Seata协调库已重新初始化。RocketMQ损坏范围收敛到两份Timer计数元数据，替换为同版本隔离实例生成的合法空结构后Broker重新健康，原测试消息仍可查询。

XXL-JOB逻辑备份保留七张可读取系统表和调度配置，损坏的历史日志行无法恢复；部署脚本受限补建缺失的官方表并拒绝任何额外表。四项本地回归、VM八表、九个任务定义及identity/merchant/platform执行器重新注册均通过。

恢复过程中另发现Alloy采集位置YAML被截断；`5d0a0f6`增加启动前校验和原样归档，只重建采集游标。最终21个容器均健康或通过专用运行端点，RocketMQ真实发送/查询及双容器重建、Prometheus七目标、Alertmanager路由、Loki采集/脱敏/持久化、Tempo OTLP持久化和Grafana三数据源均重新验收，仍只有Gateway发布18080。原MySQL和RocketMQ数据卷、恢复卷及归档均保留。证据见`docs/verification/vm-storage-recovery.json`；断电一致性、异机备份恢复和旧XXL-JOB历史日志不在已验证范围。

## 2026-10-23 trade过期关单扫描（已实现）

单体已修复过期关单类内自调用导致事务未生效，以及返库失败仍可能保留取消状态的缺陷；手工取消也改为返库失败即回滚。微服务新增每批100笔的稳定扫描、每单独立Seata事务、product幂等返库、`OrderClosed` Outbox和trade专用XXL-JOB执行器。支付竞态由`id + PENDING_PAYMENT + payment_expire_time`条件更新裁决，未赢得状态推进的一方不返库。单笔失败只保留该订单重试，不阻断同批后续订单。

本地15项定向测试和相关模块编译通过；trade V3只增加`status + payment_expire_time + id`扫描索引，没有新增公开接口。首次VM运行已确认product中断会触发Seata完整回滚；恢复后暴露后台任务自造Trace ID与Feign观测上下文不一致，签名被product按401拒绝，部署脚本自动回滚trade。内部返库随后改为继承XXL-JOB活动Trace ID。第二次运行通过业务事实核对后撞上调度中心推进下一触发时间的短窗口，仍按门禁自动回滚；最终验收把业务故障链路与快速版本恢复拆分，并要求恢复实例产生新的执行器注册心跳。

最终提交`7b5c922`构建镜像完成7组VM检查：V3索引和30秒串行任务、product中断回滚、恢复后原子关单/返库/`OrderClosed`、重复扫描、调度日志与持续启用、旧版本回滚及当前版本恢复全部通过。夹具为0，trade和product健康，只读根与唯一Gateway 18080保持。证据见`docs/verification/trade-order-expiry.json`和`trade-deployment.json`。本补偿子项标记“已实现”；15分钟RocketMQ延迟消息未实现，阶段14继续“开发中”。

## 2026-10-23 trade十五分钟延迟关单（已实现）

正式下单现在在原Seata XID内同时保存`OrderCreated`和`OrderCloseScheduled`。专用发布器把订单数据库截止时间作为RocketMQ绝对投递时间，Broker确认后才确认Outbox；5秒XXL-JOB只负责唤醒投递，不承担本地延时。专用消费者以Inbox去重，并在同一Seata调用内完成条件关单、product幂等返库和`OrderClosed`，重复、提前或订单已进入终态时不会重复返库。30秒扫描继续保留为最终补偿。

本地完整回归通过infrastructure 33项（7项环境跳过）、clients 34项和trade 45项；RocketMQ client、ACL、common与remoting均为5.3.1。代码还加入Delay类型Topic和生产/消费账号的最小权限bootstrap，以及5秒串行任务定义。VM真实准时投递、ACL、Broker中断恢复、product中断回滚、调度注册和容器边界均已验收，本子项及阶段14标记“已实现”。

首次VM启动门禁自动恢复上一健康trade镜像，并从受限异常定位到RocketMQ ACL传递的Protobuf 3.20.1与OTLP的`opentelemetry-proto` 1.8.0-alpha不兼容。根依赖管理已把`protobuf-java`和`protobuf-java-util`统一为4.32.0；四个同时使用RocketMQ ACL与OTLP的服务依赖树无多版本，infrastructure 33项（7项环境跳过）、clients 34项和trade 44项再次通过。该兼容性修复尚待VM真实启动及延迟关单故障链路复验。

兼容性修复后的受控启动确认第一处异常已消失，随后发现延迟消费者的生产与测试双构造器缺少显式Spring选择。生产构造器已加`@Autowired`并增加回归断言，trade测试增至45项；失败部署均自动恢复上一健康trade镜像，未删除卷。修复版本仍待真实全链路验收。

第三次VM运行已证明Outbox确认、Broker绝对时间投递和消费者三次重试真实发生；未关单原因收敛到`payment_expire_time TIMESTAMP`秒精度与事件毫秒值不相等。代码现以结构真源精度生成和比较截止时间，并统一Inbox消费者名与RocketMQ消费组；业务期限仍为15分钟。旧trade已自动恢复健康，修复版本待复验。

第四次运行的正常链路已得到订单取消、Inbox一条、`OrderClosed`一条和库存恢复事实，门禁误报来自脚本以小写值查询实际为`PRODUCT_STOCK_RESTORE`的product命令回执。验收查询和清理条件已对齐既有权威契约；Broker与product故障链路仍须复跑后才能完成本子项。

最终提交`745a223`完成8组VM检查：5秒投递任务与30秒扫描定义、截止前不可见与截止后一次关单、Broker中断原事件恢复、product中断Seata回滚及恢复后一次提交、Inbox与返库命令双重去重、夹具清理、旧镜像回退和当前恢复、只读根及唯一Gateway 18080均通过。最终trade镜像为`sha256:74fbab6115106d76a1439fb9570e898dcb544cdb322e4616957810abc2e75688`，512MiB限制下健康；trade、product、Broker、NameServer和Gateway均健康，受限trade日志133行无ERROR/Exception或消息密钥。证据见`docs/verification/trade-order-delay.json`和`trade-deployment.json`。未验证项保留为完整15分钟墙钟等待、固定死信重放、进程强杀、断电、多实例重试风暴和TLS。

## 2026-10-23 trade支付准备（已实现）

阶段15先迁移无写入的支付准备接口。公开路径和返回结构保持单体，trade通过identity会话取得消费者ID，再以订单和用户联合条件读取自身权威事实；仅未到期的待支付订单返回当前支付模式。MOCK继续可用，WECHAT未配置和DISABLED返回明确不可用提示，接口不创建任何支付、券、销量或账本事实。

单体同步增加订单行锁，修复不同支付幂等键并发形成多条成功支付记录的窗口；微服务支付确认将直接采用该规则。本地回归通过infrastructure 33项（7项环境跳过）、clients 34项和trade 51项。提交`9bc70f1`完成9组VM检查：真实Gateway与消费者会话、业务错误、订单/券/Outbox零写入、identity停机失败闭合与恢复、Flyway V3、夹具清理、上一镜像回滚和当前镜像恢复、只读根及唯一Gateway 18080均通过。实际OpenAPI成功信封正确引用`VoucherPaymentVO`，Knife4j可用；最终镜像为`sha256:708de423eeadc8112a6876a20471cd9c95f58fa5042907a750c2e5db8282f3bd`。支付准备标记“已实现”，阶段15保持“开发中”。

## 2026-10-23 finance运行基线（已实现）

finance占位模块已升级为独立Boot应用，配置独立`roamly_finance`数据源、V1/V2 Flyway、Nacos发现、Seata 2.5.0客户端、MyBatis-Plus、Actuator/Prometheus/OpenTelemetry和Knife4j/OpenAPI。Seata默认关闭，支付命令、退款、账本查询和结算入口均未开放。3项运行契约测试及依赖树检查通过；提交`8680cef`完成11项VM检查，确认9张业务表为空、跨库读取被拒、Nacos单健康实例、空业务OpenAPI、文档入口、Gateway隔离、首次停机回滚与恢复、只读根和唯一Gateway端口。最终镜像为`sha256:2bead72594681219f0435e266e837745c303bec48426e4362b3ba288942ef70d`，证据见`docs/verification/finance-deployment.json`。运行基线已实现，资金业务仍未实现。

## 2026-10-25 finance支付事实命令（已实现）

finance已本地增加只允许trade调用的签名支付事实命令、最小请求/回执、稳定错误结构、命令幂等和数据库nonce防重放。失败Mock只追加FAILED交易；成功Mock必须有活动Seata XID，并在同一本地分支追加SUCCEEDED交易和`PAYMENT_FROZEN/CREDIT`账本。V3以生成列和唯一索引保证同一订单只有一条完成支付生命周期，覆盖成功、部分退款和已退款，避免不同幂等键绕过应用查询。

本地infrastructure 33项（7项环境跳过）和finance 16项通过，编译成功；依赖树确认Seata 2.5.0、MyBatis-Plus 3.5.17、Springdoc 3.0.3与Boot Validation 4.0.8单版本。远程最小权限身份、实际签名HTTP、V3、失败事实、成功门禁、唯一约束、OpenAPI、Gateway隔离和跨版本恢复脚本已完成，待源码提交后在VM执行。成功支付Seata分支、trade支付编排、发券、销量和公开响应未实现，本切片及阶段15不提前标记“已实现”。

首次VM启动门禁确认V3已通过校验，但应用缺少`IdentifierGenerator` Bean，finance在开放端口前停止且脚本自动恢复`8680cef`健康镜像。修复补入与其他写服务一致的可覆盖默认雪花生成器和装配测试；没有回退迁移、清表或删除卷，修复版本待重新部署。

修复镜像随后已健康启动，但首轮验收在业务请求前把Actuator的`application/*+json`响应误按字节流处理，脚本再次恢复上一健康镜像。验收工具现同时接受标准JSON和结构化JSON媒体类型；本轮不能计为业务通过，待新提交完整复跑。

最终提交`8169154`构建镜像完成13组VM检查：签名失败支付、幂等重放与冲突、服务身份和外部Bearer隔离、无XID成功分支失败关闭、支付与命令回执同事务、V3完成支付唯一约束、实际OpenAPI/Knife4j、Gateway内部路径隔离、finance跨库拒绝、Nacos、夹具清理、旧镜像回退和当前恢复、只读根/受限日志/唯一Gateway端口均通过。最终finance镜像为`sha256:b3e81827d4b0b5bac432c7daf9cfb18fcca0905edc89e3ff571ccba1822eed55`，证据见`docs/verification/finance-payment-capture.json`。冻结账本成功事实、Seata真实分支、trade编排、发券和销量仍未验证，本切片与阶段15继续“开发中”。

## 2026-10-25 trade支付全局编排（已实现）

公开支付路径、DTO、VO、状态和错误边界保持单体。trade新增finance签名客户端与只读事实解析，确保相同幂等键永远复用首次支付结果；finance命令指纹不再把Mock场景和客户端时间误判为业务身份差异，但用户、订单、门店、金额或渠道改变仍冲突。成功支付由trade在订单行锁后发起Seata，依次提交finance支付/冻结账本、trade订单/用户券/Outbox和product销量；失败Mock仅提交FAILED事实。

发券实现覆盖订单数量、订单内序号幂等、12位随机券码三次碰撞重试、券码SHA-256摘要、次卡总次数、固定区间或购买后天数有效期，以及四项金额最后一券承接余数。支付Outbox包含`PaymentSucceeded`、`VoucherIssued`和实时`PAYMENT_UPDATED`，全局提交明确后才解除PENDING。当前本地infrastructure 33项（7项环境跳过）、clients 35项、trade 61项、finance 19项全部通过，聚合编译成功；尚未部署本次源码，真实三服务提交/回滚、支付与关单并发、实际OpenAPI、Nacos和镜像回滚仍待验证，阶段15继续“开发中”。

首次VM验收在服务健康后由首个成功支付夹具触发门禁：验收工具使用数据库会话`NOW()+15分钟`直接写`TIMESTAMP`，与应用固定`Asia/Shanghai`读取相差8小时，订单被正确判定为`ORDER_PAYMENT_EXPIRED`。脚本已清理夹具并自动恢复上一版trade/finance；业务库、卷和中间件未删除。修复仅把直写夹具设为足够远的未来时间，不改变应用和正式下单的15分钟业务规则，待重新部署。

第二次VM验收中，新trade与finance容器均通过健康检查，finance也随后完成Nacos注册，但部署工具在trade的长连接订阅收到新注册版本前立即发起首个支付，因而按设计返回`FINANCE_AUTHORITY_UNAVAILABLE`。脚本再次清理全部夹具并自动恢复上一版trade/finance，未删除业务数据或卷。部署门禁现要求Nacos只返回当前finance容器的单一健康实例，并额外等待trade订阅传播后才允许业务验收；修复版本待完整复跑。

第三次VM验收通过新的Nacos精确门禁后，首个finance只读解析已实际到达目标服务，但finance以403拒绝；这排除了实例发现失败，问题收敛到内部请求上下文或签名范围。验收脚本清理夹具并恢复两项旧服务。trade受限日志现记录finance的稳定内部错误码而不记录令牌或请求正文，用于继续定位拒绝原因；支付事实仍未形成。

受限日志和调用顺序进一步确认：事务外首次解析成功，订单行锁后的第二次解析因Seata附加当前`TX_XID`而触发旧只读白名单。二次解析用于关闭不同幂等键并发窗口，不能删除；客户端现显式传入并签名当前XID，finance允许无XID或单一已签名XID的只读解析，继续拒绝外部Bearer、正文、查询串和幂等头。更新后的infrastructure 33项（7项环境跳过）、clients 35项、trade 61项和finance 19项全部通过，真实VM修复待复跑。

第四次VM复跑表明显式XID仍被拒绝，原因是Seata Feign传输层在已有头后追加了第二个同值`TX_XID`；签名值没有变化，但finance原门禁把任何重复头都视为歧义。接收端现仅兼容全部同值的重复XID并归一为一个逻辑值，冲突XID仍以403拒绝；其他身份头继续要求严格单值。上一版trade/finance已自动恢复，夹具清零，修复待复跑。

第五次VM复跑已通过上述XID门禁，finance成功支付写入阶段却由Seata 2.5.0在解析`payment_transaction LEFT JOIN fund_ledger_entry ... FOR UPDATE`时抛出`SQLJoinTableSource`类型错误。该次全局事务未形成成功支付、券、销量或账本，脚本已清理夹具并恢复旧服务。修复把完成支付锁定改为单表`FOR UPDATE`，冻结账本门店在同一事务内另行查询，仍保持先锁支付事实、再核对门店的并发与业务语义；新增源码回归门禁阻止JOIN重新进入锁定SQL，待本地和VM复验。

该修复本地通过infrastructure 33项（7项环境跳过）和finance 20项，finance编译成功；VM仍待复跑，因此阶段15状态不变。

第六次VM运行已经完成全部支付业务、回滚恢复和OpenAPI断言，但立即事务清理检查未通过，因此按门禁自动恢复旧服务。第七次带分类计数的复现表明三个业务库undo、协调器branch与lock都已为零，唯一记录是状态为回滚中的支付全局会话；Seata日志确认各分支和全局回滚请求均已成功，约70秒后`SyncProcessing`清除该会话。验收上限由60秒修正为120秒并仍要求六类行同时清零，不忽略或人工删除残留，业务验收待完整复跑。

提交`55d9c07`的最终复跑通过10组检查并更新`docs/verification/trade-payment.json`：成功支付原子提交三服务事实，失败支付和两类重放符合单体语义，注入末端故障后三库回滚且原键可恢复，部署OpenAPI、Nacos、事务行清理、夹具清零、支付版本间回滚恢复及容器隔离均通过。最终trade/finance镜像分别为`sha256:027d9b0897247fe07740f404d77552077ba207ab8c49f1b19afd91093912db9c`和`sha256:495444e380df6af94234e14a7d9ef3f44e9e94a03c2f6970b9ff3e514c661067`。

随后新增`verify_trade_payment_race.py`，在真实RocketMQ延迟消息和XXL-JOB下分别固定两种锁顺序：支付先持有trade订单行时，延迟关单不返库存且最终只保留PAID全套事实；关单先条件取消时，支付返回409且不形成支付、券、销量和账本事实。两种结果的Outbox、Inbox、product命令均只写一次，三业务库undo和Seata协调表最终清零，夹具清零，证据见`docs/verification/trade-payment-race.json`。阶段15标记“已实现”。

安全日志版本的支付业务检查已通过。部署工具读取上一版已验证元数据：已实现支付时要求trade公开支付和finance解析路由同时存在，未实现时要求同时缺失；`55d9c07`已完成上一支付版本回滚和当前版本恢复。

竞态首次运行由安全失败码定位到Broker返回`SERVICE_NOT_AVAILABLE`。RocketMQ `store.log`确认虚拟机根分区满导致定时消息持久化失败并触发磁盘保护；清理未被任何`*-verified.json`引用的旧不可变发布目录后，磁盘占用由98%降至64%，Broker自行标记磁盘恢复可写。全过程保留10个当前已验证发布目录和全部Docker数据卷。竞态复跑通过后不再调整业务实现。

### 阶段16券码核销预览（已实现子项）

trade已实现原`POST /v1/merchant/redemptions/previews/by-code`：独立商户会话签名调用、券码SHA-256检索、门店隐藏、状态与有效期校验、product核销展示快照和五分钟Redis预览上下文。product而非trade生成券型、权益、有效期和使用规则文案，且不因商品后来下架拒绝已发券履约。预览不修改任何业务表或Outbox。clients 35项、product 106项、trade 67项通过；`f62e955`在VM完成9组真实检查、依赖故障恢复及跨版本回滚，证据为`docs/verification/trade-redemption-preview.json`。该接口标记“已实现”，阶段16仍为“开发中”。

### 阶段16固定二维码与扫码预览（已实现子项）

trade已实现原消费者`POST /v1/users/me/vouchers/{voucherId}/qr-tokens`与商户`POST /v1/merchant/redemptions/previews/by-qr-token`。业务时机保持单体惰性签发：首次打开券二维码时才写既有`user_voucher_qr_code`，并发由唯一约束仲裁，后续返回同一固定HMAC令牌；扫码端验证签名、到期、用户绑定、门店范围、券状态和product展示快照，只写五分钟`QR_CODE` Redis上下文。基础设施33项（7项跳过）、clients 35项、trade 74项通过；`3e4766b`在VM完成9组真实会话、错误语义、只读性、三类依赖故障恢复、OpenAPI/Knife4j、内部隔离、夹具清理和跨版本回滚检查，最终镜像为`sha256:a66e60cb4a46d054f4630de893ddffd7bae6a1779f8f1670c10874c81655de5f`，证据为`docs/verification/trade-qr-preview.json`。两个接口标记“已实现”，阶段16仍为“开发中”。

### 阶段16确认核销与次卡账本（已实现子项）

trade使用一次性预览摘要和双唯一约束防重，在Seata事务内锁券、按次递减、保存核销快照并追加领域/实时Outbox；finance以独立最小权限命令固化费率、金额分摊和两条不可变账本。完整回归已通过infrastructure 33项（7项环境跳过）、clients 36项、merchant 149项、product 106项、trade 85项和finance 26项。

首次VM发布因trade生产入口漏注册新Feign客户端未健康并自动恢复上一镜像；`82e5005`修复后完成11组检查。真实单次券、三次券末次余数、默认及门店费率、Redis重现后的跨键防重、Seata末端故障双库回滚、finance中断恢复、OpenAPI/Knife4j、V4索引、每次两条账本、夹具清理及四服务跨版本恢复全部通过；证据见`docs/verification/trade-redemption-confirmation.json`。本子项标记“已实现”，撤销和多实例竞争等故障范围尚未完成，阶段16仍为“开发中”。

### 阶段16核销撤销与反向账本（已实现）

trade已完成公开撤销入口、权限/门店范围、核销与券行锁、单次及次卡次数恢复、状态快照、单调事件版本和Outbox；finance已完成原账本锁定、退款/结算门禁、确定性内部幂等及两条反向账本。单体同步修复并发重复撤销和退款申请竞态，退款申请按券ID有序锁同一券行。微服务本地完整回归为infrastructure 33项（7项环境跳过）、clients 37项、trade 90项、finance 29项，单体专项6项通过。

提交`879ffb8`在VM完成12组检查：核销员拒绝、单次与次卡恢复、幂等重放、不可变反向账本、退款/结算门禁、末端trade故障的Seata双库回滚、finance停机恢复、版本3事件、真实OpenAPI/Knife4j、Gateway内部隔离、Flyway不变、技术表/夹具清理、上一双服务版本回退及当前恢复均通过。最终trade/finance镜像分别为`sha256:ab78a1227714edac76267219699dd900f46204e9f101ce4e935261b12a8849b4`和`sha256:e763271b01d401e6d7417f626f72989b74780d565463d12afdfbcea9a8c9d25a`，证据见`docs/verification/trade-redemption-reversal.json`。阶段16标记“已实现”；退款/结算落地后的真实并发竞态、强杀、断电、多实例和TLS留待阶段17/18及运行验收。

### 阶段17消费者退款申请（已实现子项）

已新增消费者单券/订单退款公开入口、finance到identity会话校验、finance到trade签名退款预占、trade固定锁顺序和发券时退款规则快照，以及finance退款主表、逐券明细、执行尝试与三类Outbox。订单、券、金额、门店和退款规则均由trade权威回执提供，finance不读取trade/product数据库；历史商品标题由finance V4固化。公开与内部命令均实现同键同指纹重放、同键异请求冲突。

本地完整回归通过infrastructure 33项（7项环境跳过）、clients 38项、product 106项、trade 95项和finance 35项，共307项零失败。源码提交`f181654`后，部署验收提交`e580b72`完成23组VM检查：真实服务身份、商品退款规则快照、单券/订单退款、幂等冲突、V5/V4、双库提交与末端finance失败回滚、identity/trade停机恢复、实际OpenAPI/Knife4j、Gateway内部隔离、跨库拒绝、技术表和夹具清零、上一四服务版本回退及当前恢复均通过。最终product/trade/finance镜像分别为`sha256:76a99a53f1848cc09511fa078dd64b59e4e92707725fb74e9c1fbaeb02364b1a`、`sha256:02b931a552d9deeea1bd0018490bb29012a8cf5156a20cabd150befce2d82efd`和`sha256:4fea731adeaab085b6f5e6d33709d03dfdfb6b4ea53f4b26c52718148ae27ce5`，证据见`docs/verification/finance-refund-request.json`。该次提交把退款申请子项标记“已实现”；当时尚未实现的退款查询由下一子项补齐，审核、Worker租约、渠道执行、重试、结果回写和资金冲回仍未实现，因此阶段17整体保持“开发中”。

### 阶段17消费者退款查询（已实现子项）

已完成消费者退款列表、详情和时间线三个原公开接口的本地实现。finance每次以identity权威会话确定消费者，列表按创建时间与ID稳定倒序、可按单体状态枚举过滤，并一次批量读取逐券明细；详情和时间线使用`refundId + userId`隐藏越权资源。时间线只读`voucher_refund`和`voucher_refund_attempt`投影，不产生业务写入或跨库查询。字符串ID、分页约束、状态错误、404归属隐藏和时间线节点保持单体契约。

本地聚合回归通过infrastructure 33项（7项环境跳过）、clients 38项、product 106项、trade 95项和finance 40项，共312项零失败；没有依赖、配置、迁移或数据库结构变化。提交`6bcec46`完成11组VM检查，覆盖真实Gateway与登录、分页/过滤/归属/时间线、非法参数、真实MySQL业务事实零写入、identity停机恢复、实际OpenAPI/Knife4j、V4与跨库拒绝、夹具清零、上一finance版本回退及当前恢复。最终finance镜像为`sha256:61ed35f07aaa2d58831e8de3bc877b2c3a9d934714bffd8af85e932c101f9102`，证据见`docs/verification/finance-refund-query.json`。三个查询接口标记“已实现”；阶段17因审核、Worker、渠道执行、重试和资金冲回未完成继续“开发中”。

### 阶段17管理端退款只读工作台（已实现子项）

已完成管理端退款列表、详情和时间线。finance使用单独的管理员服务身份向identity实时校验`REFUND_MANAGE`，列表保持queue优先于status以及八类审核/执行队列语义，详情和时间线只读finance自有事实。17项定向测试通过，首次编译发现finance模块未引入Lombok后改为沿用本模块原生SLF4J，没有新增依赖。

部署前契约复核发现路径ID的正则注解会把字母ID提前转换成`VALIDATION_FAILED`，与单体统一`INVALID_ID`错误码不一致。finance现让管理端及消费者详情/时间线都直接进入既有字符串ID解析器；补充3项Controller测试通过，未改变合法ID、分页、权限或数据库行为。

独立VM工具使用只含`identity.admin.verify`范围的finance管理员身份，凭据留在远端0600文件。提交`3340db6`构建并部署finance镜像后完成12组检查：八类工作队列、权限拒绝、分页/过滤/详情/时间线、统一`INVALID_ID`、identity中断恢复、业务事实零写入、实际OpenAPI/Knife4j、V4与跨库拒绝、夹具及nonce清零、上一双服务版本回退和当前恢复、只读根与唯一Gateway端口全部通过。最终finance镜像为`sha256:b760cf78803262d8a0dcc7729a4444e8cd1f35e840cd5cc48586ba73adc06b6d`；证据见`docs/verification/finance-admin-refund-query.json`。三个查询接口标记“已实现”，审核、渠道执行和资金冲回仍未实现。

### 阶段17管理端退款审批与驳回（已实现子项）

本地新增两个原公开审核接口、finance V5订单审核协调表和trade签名审核命令。审批/驳回通过10秒Seata事务同时推进finance审核事实、trade订单与券、执行尝试及版本化Outbox；同订单先锁协调行，trade内部先锁订单再按券ID锁券，修复两笔并发驳回都跳过最终订单汇总的风险。单体同时修复最长合法公开幂等键追加执行后缀后超过数据库列上限的问题，并为驳回说明补1至500字符边界。

本地Controller、事务、锁顺序、Feign签名、内部过滤和非破坏性迁移测试已通过；首次VM同订单并发验收发现协调锁等待前建立的可重复读旧快照会漏掉最终订单汇总，部署工具安全回退旧版本。其他活动退款改为`FOR UPDATE`当前读后，六模块聚合回归共223项通过，基础设施7项环境测试按设计跳过。

提交`7f31ffe`的复验完成10组检查：审批/驳回、Outbox、末端finance失败双库回滚与原键恢复、同订单并发最终汇总、认证与参数、实际OpenAPI和内部路径拒绝、finance V5与跨库拒绝、夹具清零、三服务旧版本回退/当前恢复、只读根及唯一Gateway `18080`均通过。trade镜像为`sha256:3580e18edb409b236a3e57d29b4553d8a4c38e056e5fd6d2e4b46df226e1e927`，finance镜像为`sha256:779a9f310697b20373ac81aceb155e70d29f22dd9eb05be30bf79acb97381f0d`。本子项标记“已实现”；渠道Worker、事务外Mock调用、结果回写和资金冲回仍未实现，阶段17整体继续“开发中”。

### 阶段17退款渠道执行与结果恢复（已实现）

已完成本地源码：finance 30秒条件租约、事务外确定性Mock渠道、10秒重试与三次失败人工处理、过期Worker拒绝、trade结果命令、Seata结果事务、支付/逐券/不可变冲回账本、版本化Outbox、RocketMQ唤醒/Inbox/死信和XXL-JOB补偿扫描。trade结果完成时间不纳入业务指纹，消除同一渠道结果恢复重放的误冲突。

本地完整回归通过infrastructure 33项（7项环境跳过）、clients 40项、trade 104项和finance 66项。VM最终完成真实数据库、成功/首次失败/持续失败/延迟四场景、Seata末端回滚、过期Worker租约恢复、Broker中断与原eventId恢复、XXL-JOB、实际OpenAPI、内部路径隔离、夹具清理及双服务跨版本回滚。

最小权限运行配置已完成真实部署：finance事件发布、退款消费、死信发布使用三个独立RocketMQ身份；9995端口的finance XXL-JOB执行器及`financeOutboxDelivery`、`financeRefundExecution`两项幂等任务已注册并触发。Python语法、RocketMQ探针、基础设施33项（7项环境跳过）及VM专用ACL门禁均通过。

VM门禁以精确夹具验证四种渠道结果、租约过期、Seata末端回滚、Broker中断、重复消息、实时Inbox、OpenAPI、内部隔离和跨版本恢复。毒消息死信查询、进程强杀、断电、多实例争抢和TLS保留为后续韧性验收。

首次VM启动在夹具阶段前被健康门禁拒绝，上一trade/finance镜像已自动恢复。原因是finance发布器的运行构造器与测试构造器并存时缺少显式注入标记；现已为运行构造器添加`@Autowired`并补回归检查，业务处理逻辑和数据结构未变，等待复跑。

第二次启动发现finance旧的包级MyBatis扫描把`FinanceRefundGateway`端口误注册为假Mapper，与真实Mock实现冲突；旧镜像再次自动恢复。finance没有Mapper接口，已移除无效扫描并补运行契约，等待复跑。

执行器注册环境变量、退款主表重试计数和RocketMQ订阅组三处运行偏差依次被门禁发现并分别修复，所有失败运行均清理夹具并自动恢复上一健康版本。最终提交`31a3d8c`通过11组VM检查：四种渠道结果、过期租约、Seata回滚及原键恢复、Broker中断保留与恢复、重复eventId单Inbox/单结果/三账本、platform实时Inbox、专用ACL、实际OpenAPI、内部路径拒绝、只读根、唯一18080端口及双服务旧版回滚/当前恢复。trade与finance镜像分别为`sha256:a67c4d4af01e684871bce901552489a2c221f3c637712ade06b93d62ef0dfb63`和`sha256:6766179cbbfd3f67955e7120609fd77c81f60e54f7566e8719c1d23d22c1f79b`，证据见`docs/verification/finance-refund-execution.json`。本子项标记“已实现”；绝对租约P1已由V9专项验收，阶段17整体仍因真实渠道、强杀/多实例和全量验收而保持“开发中”。

### 阶段18管理端服务费与账本查询（已实现子项）

已完成服务费规则查询/更新、不可变账本稳定分页和平台资金总览四个管理端接口的本地实现。finance通过identity实时校验`COMMISSION_MANAGE`，服务费更新增加版本并发门禁和持久幂等回执；单体同步修复了接收版本/幂等键却未使用的缺陷。

本地回归为infrastructure 33项（7项环境跳过）、clients 40项、finance 73项，零失败。本切片不新增Flyway，finance继续为V5。

首次VM定向替换在业务夹具前因`AdminFinanceService`多构造器未显式选择运行入口而不健康，部署工具已恢复旧finance。补充`@Autowired`和反射回归后，提交`7f43ff0`完成11组VM检查：权限、默认规则与参数、幂等和版本冲突、真实并发单赢家、账本与汇总、identity故障关闭与恢复、实际OpenAPI、内部路径隔离、数据库边界、夹具清理、旧版本回滚及当前恢复均通过；未修改健康阈值或忽略启动失败。证据为`docs/verification/finance-admin-ledger.json`和`finance-deployment.json`。该子项标记“已实现”，阶段18因商户资金、核销收入拆分与结算/导出未完成而继续“开发中”。

### 阶段18商户累计资金与服务费政策（已实现子项）

已实现`GET /v1/merchant/finance/summary`和`GET /v1/merchant/finance/service-fee-policy`。两者都实时读取merchant权威会话并锁定该账号门店，分别只读finance自有账本与服务费历史；未增加Flyway或跨库查询。定向12项及完整infrastructure 33项（7项环境跳过）、clients 40项、finance 81项测试零失败。

首次VM的非法账号夹具被真实数据库约束拒绝并自动恢复旧版本；修正后提交`f944476`完成8组检查：认证/激活状态、两门店隔离、服务费门店优先与平台回退、merchant停机恢复、实际OpenAPI、内部路径拒绝、V4/V5和跨库拒绝、夹具清零、跨版本回滚恢复、只读根及唯一Gateway端口均通过。证据见`docs/verification/finance-merchant-summary.json`。两条接口标记“已实现”；今日收银由下一小节的trade最小权威日汇总完成，阶段18继续推进结算与导出。

### 阶段18商户自然日收银（已实现子项）

已实现`GET /v1/merchant/finance/today`、trade最小门店日核销汇总、独立只读服务身份、finance本域退款日汇总和V6查询索引。组合逻辑保持单体金额、去重、默认北京时间日期和错误语义；同时补齐finance查询参数类型转换为稳定400的缺陷。提交`27c6d29`完成7组VM检查：认证/激活/日期、真实金额与次卡次数、多券退款防放大、双门店隔离、trade停机恢复、实际OpenAPI、内部路径拒绝、V6与跨库拒绝、夹具清零、跨版本回滚恢复、只读根及唯一Gateway端口。证据见`docs/verification/finance-merchant-today.json`；阶段18继续推进结算与导出。

### 阶段18结算批次查询（已实现子项）

已实现管理员与商户结算列表/详情四条原接口、`SETTLEMENT_MANAGE`实时权限、权威门店隔离、稳定倒序分页、字符串ID和跨店隐藏。查询只读finance本域`settlement_batch`；V7仅增加管理员分页索引，商户继续使用门店日期唯一索引。首轮本地测试发现独立MVC不启用方法校验代理时非法分页可放行，现由入口确定性校验并保留注解/OpenAPI约束。最终提交`757a6bc`完成9组VM检查：真实权限与参数、排序分页和详情、双门店隔离、依赖停机恢复、实际OpenAPI、V7、跨库拒绝、零业务写入、夹具清理、V6旧镜像回退与当前恢复、只读根和唯一Gateway端口。证据见`docs/verification/finance-settlement-query.json`；生成、重试和导出仍未实现。

### 阶段18 T+1结算生成与首次Mock执行（已实现子项）

已实现北京时间02:00串行任务、前一自然日账本筛选、单体金额方向映射、门店/日期批次幂等、V8账本全局唯一栅栏、固定出款幂等键、30秒租约、事务外Mock和独立结果事务。成功与失败均在结果事务追加领域及实时Outbox，默认成功结果保持单体一致；失败留给后续显式重试。聚合测试通过infrastructure 33项（7项环境跳过）、clients 41项和finance 102项。提交`0954537`完成11组VM检查，覆盖真实V8、任务注册、账本/批次/明细/尝试、重复触发、过期租约、Broker中断与恢复、platform Inbox、夹具清理、V7镜像兼容V8和当前恢复；证据见`docs/verification/finance-settlement-generation.json`，本子项标记“已实现”。

### 阶段18结算失败重试（已实现子项）

已实现管理端公开重试、实时权限、幂等键格式、失败批次锁定、新尝试和既有事务外Worker复用。同键同批次在成功后仍可重放，同键跨批次、新键重试成功/处理中批次均稳定冲突；不同批次并发复用同键时由数据库唯一约束裁决，并通过“先插尝试、后推进批次”避免败方残留半状态。首轮VM竞争门禁发现唯一键失败后的普通读受可重复读旧快照影响，部署工具清理夹具并恢复上一健康镜像；`73eea70`改用`FOR UPDATE`当前读后完成11组VM检查，覆盖权限/参数、重试/重放/冲突、真实竞争、事件、identity故障、OpenAPI、V8、跨库拒绝、清理及回退恢复。单体`8827309`已同步业务边界；证据见`docs/verification/finance-settlement-retry.json`，本子项标记“已实现”，阶段18仅剩导出。

### 阶段18 finance同步导出（已实现子项）

已实现退款、账本、结算三类finance自有资源和三个兼容别名的同步XLSX导出。Gateway以六条精确路由覆盖这些字面路径，其他导出资源仍走原platform通配路由；finance只读本库三张事实表并按资源实时鉴权，10001行读取用于强制10000行上限，输出保留单体列、别名文件名和错误语义并防止公式注入。本地回归通过infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和finance 115项。首轮VM门禁因额外绑定platform 404错误体而回退旧版，确认两容器健康后仅移除该非业务断言；提交`0ebee56`完成10组真实检查，含XLSX、权限、超限、故障、OpenAPI、数据库边界、清理及双服务回退恢复。证据见`docs/verification/finance-export.json`，本子项标记“已实现”；跨merchant/product/trade/platform的其余导出继续拆归各数据所有者。

### 阶段18 platform审计同步导出（已实现子项）

已实现审计三别名导出、`AUDIT_READ`实时鉴权、本地审计表查询、10000行门禁和安全XLSX。未知资源在身份与数据库访问前拒绝；原platform通配路由继续承接，finance六条精确路由不受影响。4项Service和1项Controller测试通过，11项外部环境运行测试按条件跳过；无DDL或依赖变化。提交`5ddfda7`完成9组VM检查，覆盖真实XLSX/超限、权限、identity故障恢复、实际OpenAPI、V6与跨库拒绝、夹具清零、旧版本回滚恢复和容器隔离；证据见`docs/verification/platform-audit-export.json`，本子项标记“已实现”。

### 阶段18 merchant入驻申请同步导出（已实现子项）

已实现入驻申请三别名、`MERCHANT_APPLICATION_REVIEW`实时鉴权、merchant本地申请表查询、10000行门禁和安全XLSX。Gateway新增三条字面精确路由，finance精确路由与platform通配兜底不受影响；同一`merchant-applications`请求可复用现有拦截器已取得的权威管理员结果，避免重复调用identity，另外两个别名仍由Service实时鉴权。完整回归通过infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和merchant 156项；无DDL或依赖变化。提交`1845289`完成10组VM检查，覆盖真实XLSX/超限、权限、platform兜底归属、identity故障恢复、实际OpenAPI、V4与跨库拒绝、夹具清零、双服务回退恢复和容器隔离；证据见`docs/verification/merchant-application-export.json`，本子项标记“已实现”。

### 阶段18 product商品同步导出（已实现子项）

已本地实现`vouchers`、`voucher-products`和`voucher_products`三别名同步XLSX导出。Gateway以三条字面精确路由将请求归product，其他资源继续由platform通配兜底；product在读数据前实时校验`VOUCHER_REVIEW`，只读自有`voucher_product`并以10001行探测10000行上限。列集、别名文件名、字符串ID、XLSX响应和公式注入防护已与单体对齐。

本地定向测试为Gateway 5项和product导出4项；完整回归为infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和product 110项，零失败。无新增依赖或DDL，product结构仍为V2。提交`d09043c`完成10组VM检查，覆盖权限、三别名真实XLSX、10001行、platform兜底归属、identity故障恢复、实际OpenAPI、V2与跨库拒绝、夹具清零、双服务回退/恢复和容器隔离；证据见`docs/verification/product-export.json`，本子项标记“已实现”。

### 阶段18 trade订单与核销同步导出（已实现子项）

已实现`orders`与`redemptions`两类同步XLSX导出。Gateway以两条字面精确路由将请求归trade，未知资源继续由platform通配兜底；trade在读数据前使用独立管理员服务身份向identity实时校验`TRADE_READ`，只读自有`voucher_order`与`voucher_redemption`并以10001行探测10000行上限。列集、字符串ID、文件名、错误语义及公式注入防护与单体一致。定向测试为Gateway 5项、trade 9项；完整回归为infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和trade 114项，零失败。无新增依赖或DDL，trade结构保持V5。

首轮VM门禁因核销公式防护断言选择了未导出的商品标题而自动回退旧版并清理夹具；修正为实际导出的`reversalReason`后，提交`962b128`完成10组检查：认证和`TRADE_READ`、两类权威XLSX、platform通配兜底、identity故障恢复、10001行真实拒绝、实际OpenAPI/Knife4j、V5与跨库拒绝、夹具清零、三服务旧版回退与当前恢复、只读根和唯一Gateway端口。证据见`docs/verification/trade-export.json`。本子项标记“已实现”；V9绝对租约专项已通过，阶段18整体仍保持“开发中”，真实渠道、强杀、断电、多实例、TLS和阶段21未完成。

### 数据库边界门禁维护（已实现）

边界验收已从旧的固定87表/V2假设更新为当前迁移事实。`docs/service-technical-tables.json`明确列出platform三张恢复表和finance退款审核协调表；单体`command_deduplication`继续按技术表排除，51张业务表归属不变。Python语法、51表唯一归属、SQL/Entity/Maven边界、九库Flyway、91张精确表集、业务字段与索引基线加批准演进、九账号跨库拒绝均已通过。dev02重启后仅恢复了不映射主机端口的隔离基线MySQL/Redis容器，未删除或重建任何数据卷。证据更新为`docs/verification/database-boundaries.json`；Flyway对MySQL 8.4仍提示其已验证上限为8.1，但迁移和校验实际成功。

### 阶段19 support独立运行基线（开发中）

support已从仅含V1/V2迁移的聚合占位模块改为可构建的Boot 4服务源码，加入独立`roamly_support`数据源、Flyway安全默认、Nacos发现配置、健康与Prometheus端点、OpenTelemetry运行依赖、仅Knife4j文档入口以及Bearer/服务身份OpenAPI定义。实际业务OpenAPI保持为空，所有客服公开与内部接口仍未实现。4项support契约测试、infrastructure 33项（7项环境跳过）、模块编译、依赖树和服务边界扫描已通过。

提交`83d9ca9`完成11项VM检查：readiness、实际空业务OpenAPI、Knife4j、内部路径拒绝、八张业务表与五张基础设施表、V1/V2、跨identity库1142拒绝、Nacos单健康实例、首次部署停止回滚、当前版本恢复、只读根、受限日志和唯一Gateway端口。第一次写发布文件因dev02的Docker构建缓存占满磁盘中止，未启动容器；只清理可重建的BuildKit缓存后从92%占用继续部署，未删除镜像、容器或数据卷。第二次健康启动后因验证容器白名单缺少support而按门禁停止；精确补充白名单后完整复验通过。证据见`docs/verification/support-deployment.json`和`docs/openapi/support-deployed.json`。本运行基线标记“已实现”，阶段19因全部客服业务能力仍未实现而继续“开发中”。

提交`bf886f8`完成消费者工单列表和详情只读切片VM验收：support通过仅含`identity.consumer.verify`权限的独立服务身份，把外部Bearer交给identity权威校验；数据查询严格限定当前消费者的`applicant_type=CONSUMER`与`applicant_id`，列表不内嵌消息，详情只返回最新20条公开消息、已绑定附件和标签，保持字符串ID、未读数、SLA展示、越权隐藏与单体一致。9组检查覆盖真实Gateway、无登录/非法参数、越权隐藏、内部备注隔离、单体兼容`contentPath`、identity停机503和恢复、业务事实只读、实际OpenAPI、V1/V2、跨库1142拒绝、旧版回滚与当前版恢复；证据见`docs/verification/support-consumer-read.json`和`docs/openapi/support-deployed.json`。首次验收因测试夹具使用超出MySQL `TIMESTAMP`范围的2099年时间被1292拒绝，服务未接收业务请求且自动回滚/清理；`bf886f8`改用2037年后完整通过。该切片不实现创建、回复、消息游标、关闭、重开或附件内容读取，阶段19继续“开发中”。

提交`2344f23`完成消费者公开消息游标与已读推进VM验收：保持`before_message_id`倒序取历史后正序返回、`after_message_id`正序取新增、默认最新页和`limit+1`的`hasMore`语义；消费者只能读取本人申请工单的`PUBLIC`消息与`BOUND`附件。非空结果在同一本地事务中把已读游标单调推进到本页最新消息，使用`GREATEST`防止并发旧页回退；不修改消息、工单和附件事实。11组检查覆盖最新/before/after/空页、附件字段、游标冲突、归属隐藏、非法参数、未读归零、identity停机恢复、实际OpenAPI、V1/V2、跨库拒绝、旧版回滚及当前版恢复；证据见`docs/verification/support-consumer-messages.json`。阶段19仍因其余客服命令和端未迁移而保持“开发中”。

提交`69d4630`完成消费者工单关闭与重开VM验收：关闭严格复用单体状态白名单并建立七天重开窗口，重开只允许已解决或有效期内已关闭工单，并按受理人恢复为`OPEN/CLAIMED`、重置四小时SLA。事务仅锁定和更新support自有工单行，复用既有版本字段，不新增DDL或跨服务写入。14组检查覆盖状态迁移、时间窗口、重复命令、归属隐藏、同实例双请求并发单赢家、identity故障恢复、实际OpenAPI、V1/V2、跨库拒绝、夹具清理、旧版回滚、当前恢复和容器隔离。首次验收的已受理夹具缺少受理人，工具自动恢复旧镜像；修正夹具后完整通过。证据见`docs/verification/support-consumer-lifecycle.json`，本子项标记“已实现”，阶段19继续“开发中”。

提交`552f94d`完成消费者公开回复VM验收：消息、临时附件绑定和工单版本在support本地事务内原子提交；等待消费者或已解决状态仅在已受理时唤醒为`CLAIMED`，关闭工单和其他等待状态按单体错误拒绝。17组检查覆盖成功绑定、第二附件失败整单回滚、输入与状态门禁、同实例并发回复不丢失、identity故障、实际OpenAPI、V1/V2、跨库拒绝、清理和跨版本恢复。首次验收仅因回滚基线断言过旧而恢复上一镜像，修正后完整通过；证据见`docs/verification/support-consumer-reply.json`。本子项标记“已实现”，阶段19继续“开发中”。

提交`0c08961`完成消费者工单创建VM验收：support到trade和finance分别使用只含`trade.support-context.read`、`finance.support-context.read`的独立签名身份，两个权威服务按消费者归属只返回资源对应订单ID；support在事务外比较同一订单链路后，才以单库短事务写工单、可选首条公开消息和附件绑定。26组检查覆盖既有消费者工单全回归、真实同链路创建、归属隐藏、链路冲突、输入门禁、附件冲突整单回滚、trade/finance分别停机503和恢复、GENERAL无交易依赖、internal路径隔离、三服务实际OpenAPI、V1/V2、跨库拒绝、夹具清理、三服务旧版回滚/当前恢复及容器隔离。证据见`docs/verification/support-consumer-create.json`；本子项标记“已实现”，成功附件上传绑定因附件接口未迁移仍不在已验证范围，阶段19继续“开发中”。

提交`98039c5`完成商户工单列表与详情VM验收：support使用独立`merchant.session.verify`身份校验外部商户Bearer，merchant权威摘要补充停用来源和门店状态，保持账号停用、门店停用、绑定门店缺失及未激活的单体失败语义。查询严格按`MERCHANT + merchantAccountId`隔离，同店其他账号仍返回404；列表不内嵌消息，详情只展示最新20条公开消息、已绑定附件和商户内容路径。27组检查覆盖消费者全回归、真实MySQL、极大页码、内部备注/临时附件隐藏、merchant停机恢复、实际OpenAPI、V2/V4、跨库拒绝、夹具清理及双服务旧版回滚/当前恢复。首次业务门禁仅修正测试对`INVALID_ID`的预期并自动回滚；验收后只删除无引用的失败SHA `534c3b4`镜像标签和发布目录，当前/回滚镜像及数据卷未动，根盘剩余约820MB仍需扩容或容量治理。证据见`docs/verification/support-merchant-read.json`，两个接口标记“已实现”，阶段19继续“开发中”。

提交`39a67d8`完成商户工单创建、公开消息游标与回复的37项VM验收：merchant权威会话提供账号和门店，trade/finance以独立scope和精确路径签名按门店校验最小关联上下文，support在事务外比较同一订单链后，仅以本地事务写自有工单、消息、附件绑定和游标。覆盖跨店隐藏、同店账号隔离、等待商户唤醒、附件冲突整单回滚、两权威服务停机失败关闭与恢复、GENERAL无依赖创建、实际三服务OpenAPI、Gateway内部路径隔离、V2/V5/V8、跨库拒绝、夹具清理、旧版回退和当前恢复。首轮回归基线及发送/接收安全白名单缺口均由门禁发现，失败版本自动恢复且未删除数据卷；最终三服务运行当前SHA镜像，仅Gateway发布18080。证据见`docs/verification/support-merchant-commands.json`，三个公开接口和两个内部权威能力标记“已实现”，阶段19继续因附件命令、管理工作台、标签转交和SLA任务保持“开发中”。

客服附件对象前置切片为platform增加support专用的保存、读取和删除私有图片能力。服务身份、scope、正文签名、Nonce、幂等键、最大正文和对象键均为精确白名单；platform不保存客服元数据，support仍是`customer_service_attachment`唯一写入方。6项聚焦测试及infrastructure 33项（7项环境跳过）、clients 45项、platform 89项（19项外部环境跳过）完整回归通过。提交`f92df08`完成9组VM检查，并完成`5ddfda7 -> f92df08`回退恢复与恢复后复验；真实SeaweedFS、运行OpenAPI、Gateway隔离和唯一18080端口均通过。证据见`docs/verification/support-media-object.json`；本platform前置标记“已实现”，公开附件接口状态不变。

消费者与商户公开附件切片实现六个接口：按登录域和工单归属隔离上传、读取、删除；上传采用对象先行、元数据失败补偿删除，异常快照只补偿本次确定性白名单对象键；读取隐藏他人临时附件和非公开消息附件，删除只推进本人临时记录并幂等清理对象。无新增DDL、跨库SQL或分布式事务。8项聚焦测试和完整infrastructure 33项（7项外部环境跳过）、clients 45项、support 53项均通过。

已补充定向部署与验收工具，准备以当前Git SHA构建support镜像，只更新support容器，并复用既有identity、merchant与platform最小权限身份。门禁覆盖消费者/商户真实上传读取删除、临时与绑定状态、公开/内部消息可见性、非法图片、platform停机恢复、V2与跨库拒绝、实际OpenAPI、旧版回退、当前恢复、只读根和唯一Gateway端口；工具本身提交不表示这些VM检查已经通过。

首次VM执行已完成新support健康启动和真实消费者上传，但在临时元数据精确断言处停止；工具随后自动恢复`39a67d8`对应的上一健康support镜像，容器健康且未删除数据卷。当前只增强失败诊断为不含凭据、Token和对象正文的字段级比较结果，尚未放宽任何业务断言，也未将本子项标记为已实现。

第二次字段诊断确认唯一差异为临时期限32小时，其余工单、状态、上传者、对象键前缀、桶、MIME与字节数均匹配。根因是应用时间写入MySQL `TIMESTAMP`时的时区解释差异；代码已改为由support数据库在插入SQL中原子生成当前时间加24小时，删除时间也使用数据库时钟。失败版本仍自动恢复上一健康镜像，修复提交完成本地回归后再执行VM门禁。

提交`b796a93`修复后完成11组VM检查及恢复后完整复验：两个登录域真实上传读取删除、24小时临时期限、逐字节内容与安全响应头、消费者隔离、公开/内部消息可见性、非法图片零写入、platform停机恢复、V2和跨库拒绝、实际六路径OpenAPI、上一版回退、当前恢复、只读根、受限日志和唯一Gateway端口均通过。当前support镜像为`sha256:f14cbc75c153a06c420fe68136bbe4ceb272146c3933d1c11aeeb030f6fc0496`，证据见`docs/verification/support-attachments.json`和`support-deployment.json`；本子项标记“已实现”，阶段19继续“开发中”。

提交`42e2c55`完成管理端认领、公开回复、内部备注及附件的14组VM检查。并发认领只产生一个赢家和一条系统消息；消费者/商户回复按申请域进入对应等待状态；内部备注不改变主状态；附件链冲突使消息、已绑定附件、版本和审计Outbox整体回滚。support以本地Outbox和原eventId投递platform受限审计，platform停机时客服命令仍成功，恢复后同一事件恰好落库一次。首轮签名门禁发现调度链路与人为追踪上下文不一致，修复为复用当前调度链路后通过；未放宽签名、scope或动作白名单。运行OpenAPI、V2/V6、双向跨库拒绝、夹具清零、旧版回退、当前恢复、只读根和唯一Gateway 18080均通过，证据见`docs/verification/support-admin-commands.json`。本子项标记“已实现”，阶段19继续因转交、标签、快捷回复和SLA任务保持“开发中”。

提交`570c50c`完成管理端人工状态迁移与`CUSTOMER_SERVICE_STATUS_CHANGED`审计Outbox的16项VM验收。同步修正单体与微服务`OPEN -> CLAIMED`未绑定当前管理员的聚合缺陷，单体提交为`8f0da74`；其他迁移图、权限和错误码不变。support 13项、platform 1项和单体客服10项定向测试通过，微服务聚合回归共249项零失败。VM覆盖五条合法迁移、非法/越权/未知枚举、受理人和时间事实、系统消息、失败零Outbox、审计落库与platform停机恢复、实际OpenAPI、V2/V6、双向跨库拒绝、夹具清零、旧版回退和当前恢复。首次部署由门禁发现support生产审计白名单遗漏并触发500，业务事务完整回滚且自动恢复旧镜像；补齐白名单、继续拒绝未迁移转交动作后复验通过。证据见`docs/verification/support-admin-commands.json`，本子项标记“已实现”；阶段19仍因转交、标签、快捷回复和SLA任务保持“开发中”。

2026-10-29已本地补齐管理端工单转交和转交历史。目标管理员通过identity既有按ID权威接口确认启用状态和角色，继续复用`identity.admin.verify`最小scope；调用位于support事务外且不转发外部Bearer。转交只允许当前受理人或平台管理员代理治理，成功后归一`CLAIMED`、清空等待时间，并在support事务内原子写工单版本、只追加转交历史、系统消息和`CUSTOMER_SERVICE_TICKET_TRANSFERRED` Outbox；platform只新增该审计动作。support 11项和platform 1项聚焦测试通过，微服务聚合回归共258项零失败；未新增Flyway、服务身份或跨库SQL，VM验收前不标记“已实现”。

提交`5df34e2`完成管理端快捷回复列表、创建和软删除的24项VM验收。列表按管理员隔离个人模板并共享启用团队模板；普通客服仅维护本人个人模板，平台管理员独占团队模板维护权。创建或删除事实与对应Outbox在support单库事务内提交，platform只接受快捷回复对象的创建/删除精确审计动作。首轮门禁发现共享审计命令校验遗漏新对象，业务成功且Outbox未误确认并自动回退；补齐对象枚举后，权限、可见性、默认值、所有权、软删除、审计原因、platform停机恢复、14条运行OpenAPI、V2/V6、跨库拒绝、夹具清零、旧版回退和当前恢复全部通过。证据见`docs/verification/support-admin-commands.json`；本子项标记“已实现”，阶段19仅因SLA等剩余能力保持“开发中”。

2026-10-29已完成客服SLA刷新和七天空闲关闭。`supportSlaRefresh`与`supportIdleClose`仅由显式启用的support XXL-JOB执行器注册，不启动本地定时线程；两条任务逐项复用单体状态、时间和版本规则，并各自以一条support本库更新完成。无新增DDL、公开接口、跨库访问、Outbox或分布式事务。`mvn -pl roamly-support -am test`通过187项、零失败（7项环境测试跳过），依赖树确认XXL-JOB 3.4.2。

`8178abb`镜像完成12项最终VM门禁：分钟/小时串行调度、真实状态与时间事实、重复执行、执行器停机失败与恢复补做、V2、跨库拒绝、两任务持续激活、旧版无执行器、当前恢复后复验、夹具清零、只读根和唯一Gateway端口均通过。前三次工具执行分别发现过近触发、验证连接时区和心跳时间断言问题，均自动暂停任务、清理夹具并恢复旧镜像；业务实现未因工具问题调整。运行OpenAPI与单体基线比较得到35项客服操作完全相等。证据见`docs/verification/support-sla.json`；阶段19标记“已实现”，进程强杀、断电、多实例竞争、MySQL故障与TLS留待阶段20/22。

### 阶段8 UserRegistered 可靠发布运行验收（已实现子项）

提交`7d7179b`新增专用、可回滚的identity注册事件验收工具，并以该SHA构建不可变镜像。identity模块全量回归为25份Surefire报告、100项测试、零失败零错误；全量Python脚本语法、3项工具单测和差异检查通过。VM先完成新镜像健康启动、旧`f9cfa09`回退及新镜像恢复，再经Gateway创建两名消费者。

两次注册各自产生一条`COMMITTED/UserRegistered` Outbox，载荷仅有字符串`userId`。首条在Broker接受后确认；第二条在NameServer/Broker停止期间保持未确认且attempts为1，恢复后同一eventId确认且attempts为5，Broker均可按原Key查询。platform共享审计消费组没有为这两条Tag写Inbox或审计事实；用户、资料和identity Outbox夹具均清零。当前identity保持运行`7d7179b`，根文件系统只读，外部仍仅Gateway 18080。证据为`docs/verification/identity-registration-event.json`和更新后的`identity-deployment.json`；未来注册业务消费者、断电、多Broker、TLS及阶段21全量复验仍未覆盖。
