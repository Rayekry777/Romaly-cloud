# 店铺发现投影与公开查询对齐

2026-11-17 `e70259d`完成本轮最终VM复验。全量Bootstrap通过52页门店与2页商品、Product中断失败关闭、原runId续跑、DNS恢复窗口、并发投影保护、旧版本回滚和当前恢复；最终门禁通过真实Product Seata提交/回滚/UNKNOWN恢复、重复消费去重、完整筛选/四排序/全局分页、0至3张代表券选择和错误码。无关键词路径已实际返回正常结果，不再生成整数位置排序；100次Gateway请求P50 48.910ms、P95 93.547ms，夹具和临时触发器均为0，仅保留Inbox防重事实。证据见`verification/discovery-bootstrap.json`与`verification/discovery-final.json`，本轮“待VM复验”结论均由本段取代。

2026-11-16 第三轮门禁证明认证手动触发可靠，但Product重启后Discovery连续15秒仍命中JVM DNS缓存的旧端点，三次终态均为网络不可达。验证器现以5秒间隔最多执行8次，覆盖约35秒缓存窗口；只有`Network is unreachable`或`Connection refused`可以继续，SQL、权限、投影或其他异常一次即失败。失败批次夹具精确清零并恢复上一Discovery，证据为`verification/discovery-bootstrap-attempt-20261116T155843Z.json`；完整复验前不更新最终通过证据。

2026-11-16 第二轮Bootstrap复验没有产生新任务日志，根因是验证器直接写`trigger_next_time`与XXL调度预读存在竞争；任务元数据已推进但执行未入队。对日志频率的临时异常判断来自MySQL UTC与XXL本地时间混用，按`Asia/Shanghai`归一后确认业务任务仍按既定CRON运行。验证器现经内网SSH转发登录XXL管理端并调用官方手动触发入口，固定`executorParam`与`addressList`为空，再读取真实日志终态；既不改变CRON，也不允许测试工具指定任意执行地址。一次无夹具的真实手动Bootstrap返回200，完整故障门禁仍待提交后复验。

2026-11-16 无关键词查询修复的首次VM发布已构建并启动当前Discovery，但Bootstrap故障注入在Product重启后捕获到一次短暂`Network is unreachable`。旧门禁只查询期望200，因而忽略已产生的500并等待超时；自动恢复确认夹具为0、上一Discovery已恢复、无数据库降级和卷删除。门禁现先读取任意200/500终态，只对来源重启导致的网络不可达/连接拒绝最多重触发3次，其他500仍立即阻断。该变化不放宽业务结果，仅让故障恢复验收覆盖Docker网络恢复窗口；完整VM复验前不替换既有最终证据。

2026-11-16 历史失败夹具已完成受控恢复：一次终验失败运行在TM回滚与Product分支注册竞态后提前清理夹具，形成单笔`RollbackFailed` Dirty Undo技术残留。终验清理现遇到商品锁即保留全部夹具；专用工具的默认只读校准确认协调器、四项Undo操作、三把锁及五类业务行空集完全吻合后，显式原子清理1条Undo、3把锁、1个分支和1个全局记录，未删除业务行。Seata重启、Nacos注册、协调库边界与日志窗口复验通过。13项离线测试、语法和VM恢复均通过，证据见`verification/seata-failed-transaction-recovery.json`与`seata-runtime.json`；不改变214/214业务接口结论，阶段20仍须完成观测闭环。

2026-11-16 阶段13与`GET /v1/shops/discovery`在本期测试版范围内已实现。最终VM门禁以真实下单验证Product Seata事件只在全局提交后投影，末端失败时库存/Outbox整体回滚；人为阻断同步回调后，Outbox保持UNKNOWN且拒绝把TC `Finished`猜成成功，Trade V6的5秒持久回调任务随后以原XID明确恢复。查询门禁覆盖城市/分类/门店类型/关键词/定位覆盖、四排序、完整候选排序后分页、全部商品销量、0/1/2/3券摘要选择、Long字符串化和`400/404`错误码；100次Gateway请求P95为78.623ms。夹具与临时触发器清零，Inbox防重事实保留，Product/Trade/Discovery容器ID不变且仅Gateway 18080公开。证据见`verification/discovery-final.json`；以下旧“开发中”记录均为历史过程，已被本次验收取代。断电、多Broker/多实例高可用、TLS/mTLS及阶段21全量单体对比不属于本结论。

2026-11-16 最终单机验收工具开发记录（已由上方最终验收取代）：独立门禁覆盖真实下单产生的Seata商品提交、Trade末端失败全局回滚、Product提交回调失败后UNKNOWN保持、完整查询筛选/四排序/全局分页/券摘要/错误码，以及预热后100次Gateway请求的P95小于3秒。工具使用精确触发器和调用自有ID清理，不删除卷或业务数据，保留Inbox防重事实，并核对Product/Trade/Discovery镜像和唯一Gateway 18080；`Finished`明确保持UNKNOWN。

定制死信与受限重放子能力已实现并完成VM验收：`5d15bca`运行版本保持商品与门店单消息批次、五次重试上限、原body/eventId/路由保留及死信`SEND_OK`后ACK语义。真实合法信封配合129字符门店名触发效果失败，经过有限重试后业务Topic和固定死信各一条，Inbox/投影均为0；仍然非法的毒消息没有被重放。受限replayer仅接受原Topic=`roamly-domain-event`、Tag=`ShopDiscoveryChanged`、consumer=`roamly-discovery-shop`且eventId、producer、聚合类型、shopId和版本匹配的唯一死信。独立合法夹具按原body、原eventId重放两次后，Broker消息为2，Inbox保持1且投影时间不变。应用容器、Discovery镜像和公开端口未改变，投影夹具清零、Inbox防重事实保留；证据见`verification/discovery-dead-letter.json`。阶段13仍因其他剩余门禁保持“开发中”。

门店事件人工重复/乱序与效果失败门禁已实现并完成VM验收：`af55ce9`在真实业务版本1..7后重投原eventId，Inbox保持单行且投影四元组不变；独立eventId的旧版本、同版本旧时间只消费不覆盖，同版本新时间正常覆盖。超过投影列长度但通过信封校验的版本8在数据库效果阶段失败，Inbox与投影同事务回滚；观察失败日志后只写原eventId防重墓碑停止毒消息重试。全部注入均走Merchant Outbox、XXL、Broker和Discovery真实消费组，10组门禁通过且夹具归零。

2026-11-10状态：开发中。目标公开接口为`GET /v1/shops/discovery`，保持单体`discoverShops`的参数、错误码、响应结构、筛选、计分、排序与分页业务结果；处理方式改为discovery自有已提交投影，严禁运行时跨库Join、共享Entity或以同步读取外域数据库代替投影。

全量Bootstrap子能力已实现并完成VM验收：`ee8ceee`启用独立Discovery XXL执行器，真实以页大小2遍历55页门店与2页商品；Product中断后保留RUNNING检查点和原runId，恢复后续跑完成。版本99并发新事实未被旧快照覆盖，运行中新增缺源投影保留，运行前陈旧投影清理，夹具精确清零；最终页大小恢复200。两套独立Ed25519身份只授予Merchant/Product快照读取范围，旧Discovery健康回退后当前OpenAPI逐字节恢复。证据见`verification/discovery-bootstrap.json`。该子能力标记“已实现”，阶段13与公开接口仍因其他剩余门禁保持“开发中”。

商品增量投影子能力已实现并完成VM：`c08c4f8`通过14组真实门禁，Product公开创建/更新产生完整新快照，Pub-only账号经Broker投递，Discovery Sub-only账号以Inbox与投影效果同事务落库。重复eventId、旧版本、同版本旧/新发生时间、毒消息回滚、消费者重启/停机、Broker停机同eventId重试与恢复均通过；旧Product合同回滚、首次Discovery恢复缺席及当前恢复完成。Discovery V4现在运行，Product/Discovery实际OpenAPI和Knife4j已导出，24组件健康且仅Gateway暴露18080。该子能力标记“已实现”；全量bootstrap已由后续`ee8ceee`完成，Seata商品分支、定制死信和阶段21尚未完成，因此公开接口与阶段13仍为“开发中”。

修复后的完整商品快照已在VM通过投影写入、重复/乱序/同版本时间栅栏、毒消息Inbox/效果同事务回滚、Discovery重启和消费者停机恢复。Broker停机故障注入时商品v4事实正常提交，Outbox保持同eventId并重试9次；既有存储语义是领取后为`SENT`，失败释放租约并延后可用时间，不会回退到`PENDING`。验收门禁已改为核对`SENT`、attempts、空租约和`available_at`，恢复后再要求同eventId确认和投影追平。第二次失败仅来自旧断言，运行环境已安全恢复；后续完整复验已由`c08c4f8`通过并标记商品增量子能力“已实现”。

Product草稿全量覆盖现已在同一事务内重读更新后商品，并校验门店和目标版本后再生成审计/发现完整快照；因此标题、库存、金额、状态、版本和数据库更新时间均来自同一权威新行，重读异常会回滚。验收SQL已拆分Inbox计数、标题和版本，能够明确区分无行与NULL字段。聚焦10项测试、聚合compile和34项部署工具测试通过，无投影DDL或公开契约变化；VM完整重放、乱序、故障和回滚验证尚未执行，本节仍为“开发中”。

二级release精确清理已把根盘从89%降至73%：132个Git可重建且无保护引用候选中只删除按分配块排序的最少72个，释放约32.70GB；当前/直接回滚、ba31准备制品、60个额外候选、镜像、容器、卷、build cache和恢复目录均未删除。第二次resume已通过Product专属账号真实`SEND_OK`、ACL和应用启动，证明Broker写保护阻断已解除；真实v1事件也进入Discovery Inbox一次。投影标题仍为空并非消费丢失，而是Product草稿更新事务把更新前锁定实体交给完整快照Outbox；验收SQL同时用`CONCAT`把NULL标题误判成无行。失败后原Product、Discovery缺席状态、发布指针和自有夹具已安全恢复，完整链路仍不得标记已实现。

首次真实商品写链路已到达Product Outbox，但Broker在根盘89%时按`diskMaxUsedSpaceRatio=75`拒绝写入，事件保持`SENT`并按原eventId重试，未误标`CONFIRMED`。独立product-audit探针复现Broker code 14，排除Discovery消费导致生产确认失败。失败路径已恢复原Product、移除首次Discovery容器并清零全部自有夹具；finance V9、其他组件和消费进度未变。部署脚本已把根盘门禁从91%收紧为低于75%，并新增ACL/应用变更前的Product账号真实`SEND_OK`探针。完成二级精确镜像清理并降至73%以内前不得再次启动业务门禁。

恢复准备已完成但业务门禁尚未重跑：引用闭合审计后精确删除9个可重建且无引用的历史trade镜像，根盘从91%恢复到89%；Product、finance V9、Broker与其余组件未重建，ba31 Product/Discovery准备镜像仍在。resume工具现强制绑定失败attempt中的image ID、revision、基础层、运行配置、应用JAR和Healthcheck摘要；基础digest标签缺席时以当前verified Gateway的完整公共基础层为不可变参考，拒绝只有零散共享层的镜像。部署前后实际核对finance V1至V9，并以临时文件原子替换两个verified指针且支持部分失败恢复。相关34项离线测试通过。本段只解除安全部署阻塞，不把真实Broker/Inbox/投影链路标记为已实现。

首次VM部署已安全推进数据库V1至V4，但应用在业务夹具前因`ShopDiscoveryService`同时存在生产和测试构造器、Spring无可选注入入口而启动失败。现为生产两参构造器显式添加`@Autowired`，保留三参Clock构造器供确定性测试；真实`AnnotationConfigApplicationContext`回归及Service共6项通过。失败流程恢复原Product并精确移除本轮Discovery容器，Discovery发布指针仍不存在、投影/Inbox/Outbox事实为0；商品事件、ACL、故障恢复和公开查询尚未完成VM门禁，不得据此标记已实现。

## 单体契约真源

- 必填`cityCode`、字符串`categoryId`；可选`typeId`、最长100字符`keyword`、经纬度；`sort`默认`RECOMMENDED`，只允许`RECOMMENDED/DISTANCE/SALES/SCORE`；`page`默认1且最大1000000，`size`默认10且最大100。
- 经纬度必须同时出现且分别位于`[-180,180]`、`[-90,90]`；`DISTANCE`必须带定位。定位成功时使用解析得到的城市和区县覆盖请求城市。
- 一级分类只允许根分类1或2；二级分类必须直属当前一级分类；城市必须启用。错误顺序和`INCOMPLETE_COORDINATES`、`INVALID_COORDINATES`、`INVALID_SHOP_SORT`、`DISTANCE_REQUIRES_COORDINATES`、`INVALID_CATEGORY`、`CITY_NOT_FOUND`保持单体。
- 候选先按启用门店、城市、一级/二级分类和关键词完整筛选。关键词命中门店名，或命中当前可售商品的标题/副标题；完成筛选与计分排序后才分页，不能分页后再过滤或重排。
- `total_sold`按门店全部商品销量汇总，不限当前可售商品。推荐分保持`100 + 100*ln(1+totalSold) + 20*((score/10*comments+35)/(comments+10))`，同区县乘`1.15`，有距离时再乘`1/(1+distance/3000)`。
- 四种排序分别按推荐分、距离、总销量、评分降序或升序，均以门店ID升序稳定兜底；总数来自完整候选集合。
- 商品摘要仅使用审核通过、在售、有库存且位于销售时间窗的商品。搜索命中优先，先取销量高且价格低的一张，再取价格低且销量高的不同商品；最多两张。`availableVoucherCount`是完整可售候选数，不是返回摘要数。
- 响应保持`PageResult<ShopDiscoveryVO>`：门店卡片、一级分类ID/名称、二级分类名称、销量、可售券数和最多两张`ShopVoucherSummaryVO`。数据时间只允许通过响应头扩展，不改变原业务字段。

## 投影所有权与事件边界

discovery只写自有投影和消费状态：

```text
shop_discovery_projection
product_discovery_projection
discovery_projection_checkpoint
event_consumption
```

门店投影至少冻结门店ID、名称、状态、城市/区县、分类层级、坐标、评分、评论数和权威聚合版本；商品投影至少冻结商品ID、门店ID、标题/副标题、券型、价格/原价、次卡次数、审核/销售状态、库存、销售窗口、销量和版本。投影更新必须与`event_consumption`在本地事务去重，按`aggregateVersion`拒绝旧事件覆盖；重放沿用原`eventId`。

merchant/product/trade发布的增量事件必须携带足以覆盖投影的已提交快照；只发状态名或ID的事件不足以重建投影。全量重建使用权威快照分页和检查点，重建结束需校准增量版本，不把未提交或较旧数据覆盖在线投影。投影仅供展示，交易、库存、权限和履约判断仍回查权威服务。

## 实施与验收门禁

1. 将占位`pom`模块升级为独立Boot应用，接入独立MySQL、Flyway、Nacos、Actuator、OpenTelemetry和Knife4j；只有Gateway暴露公开路由。
2. 新增投影迁移、事件信封消费者、版本去旧、Inbox去重、检查点和受控重建/校准入口；补齐merchant/product/trade最小完整事件。
3. 实现公开查询与三类稳定排序；所有筛选、计分、摘要选择先在完整投影候选集完成，再分页。
4. 本地验证空库与升级迁移、重复/乱序/死信重放、0/1/2/多券、上下架/库存/时间窗、关键词、定位覆盖、四排序和大页码。
5. VM验证真实事件、投影重建、实际OpenAPI/Knife4j、依赖中断时只读已提交投影、跨库1142、旧镜像回退和当前恢复。展示投影P95目标小于3秒。

本地实现进度（2026-11-05）：独立Boot读取应用、V3三张投影/检查点表、匿名公开Controller、自有投影SQL、merchant城市/分类/定位最小引用、独立`merchant.discovery.reference-read`签名范围、Knife4j/OpenAPI已落地。V4进一步加入可恢复历史bootstrap：merchant/product以独立签名身份按ID游标返回最小权威快照，每页投影和checkpoint在同一本地事务提交，聚合版本拒绝旧快照覆盖，CAS游标拒绝并发旧执行者；失败续跑，完整轮次完成后才删除源端已不存在且在本轮开始前的投影。XXL handler为`discoveryProjectionBootstrap`且默认关闭。

商品实时增量链路已加入源码但默认关闭：product在原商品写事务中将完整`ProductDiscoveryChanged`快照与审计事件一并写入自身Outbox，库存预占、返还和销量确认也通过原命令幂等事务追加快照；交易分支事件保存Seata XID并保持`UNKNOWN`，trade全局事务切面成功返回后通过独立签名命令提供明确提交证据，命令明确拒绝继续携带`TX_XID`。回调失败时product有限扫描UNKNOWN并只接受TC明确`Committed/rollbacked/TimeoutRollbacked`终态，`Finished`及查询失败仍不猜测。既有Outbox发布器复用product专属ACL账号向`roamly-domain-event`投递，并在审计与发现事件都积压时公平交替领取，任一队列为空时服务另一队列。discovery使用独立消费组和ACL凭据，只订阅该事件；启用时nameserver、ACL凭据、消费组和物理Topic必须先通过非空及格式校验，否则消费者失败关闭。消息校验生产服务、聚合类型、ID、版本与必要快照字段后，通过本库`event_consumption`和投影更新同事务提交。重复`eventId`直接确认，乱序事件由`aggregateVersion`及同版本`occurredAt`栅栏阻止覆盖，投影始终不参与交易判断。草稿删除事件保留不可售快照，后续完整bootstrap会清理源端已删除行，不会使已删除草稿进入公开候选。

门店实时增量链路已实现并在VM启用：merchant V5为`shop`增加不参与治理乐观锁的`discovery_version`并从原`version`回填；审核建店、门店治理及成功点评创建/更新/删除在原本地事务内递增该版本并写完整`ShopDiscoveryChanged`。既有`ShopReviewChanged`继续只保存点评媒体恢复所需的不完整事实，新发布器以生产服务和eventType精确领取，使用与实时通知分离的ACL生产账号。discovery使用独立`roamly-discovery-shop`消费组和ACL账号，只订阅门店事件；信封与完整载荷校验后，以本地Inbox和门店投影同事务提交。实时投影及bootstrap均使用版本优先、同版本`occurredAt`不倒退的栅栏，避免历史重建覆盖较新实时快照。幂等治理重放和已删除点评的重复删除不追加新事件。

运行验收确认：merchant两个RocketMQ Producer均使用显式Qualifier并与既有实时通知同时启用；门店消费组使用`CONSUME_FROM_FIRST_OFFSET`，Discovery停机期间的已提交积压在恢复后追平。`merchantDiscoveryDelivery`已注册为五秒CRON、首节点、串行、60秒超时和两次重试并保持启用。

当前已验证：Discovery V3/V4与Merchant V5真实MySQL、商品与门店非Seata业务事件、独立最小ACL、Outbox/Broker/Inbox/投影、治理幂等、重复eventId、旧版本、同版本时间栅栏、Inbox效果事务回滚、固定死信生产及受限原eventId重复重放、Discovery与Broker中断恢复、商品与门店应用跨版本回滚、实际OpenAPI/Knife4j、门店投递任务，以及独立执行器驱动的真实多页全量bootstrap和来源中断续跑。当前未验证项为Seata XID商品分支、重放审批与保留告警、断电、多执行器、多Broker、TLS和阶段21全量单体对比。商品和门店增量开关均已在VM启用，本接口仍因剩余范围保持“开发中”。

本地验证：商品链路原P1/P2聚焦43项及五模块529项保持通过。门店链路新增迁移、完整快照、精确Outbox领取、Broker失败保留、独立Inbox重复去重、非法生产者/版本拒绝、完整投影与版本时间栅栏测试；最终`mvn -pl roamly-merchant,roamly-discovery -am test`六模块合计332项、0失败、0错误、8项条件跳过。RocketMQ client/ACL仍由既有BOM解析为5.3.1。

门店运行证据：`08ba94b`完成正式V4→V5和空库V1→V5、既有`update_time`保留、版本1..7的建店/治理/点评完整快照、Pub-only/Sub-only ACL、两类中断恢复；`af55ce9`补齐原eventId重复、旧版本、同版本旧/新时间、合法信封效果失败及Inbox/投影同事务回滚。旧版本回退与当前恢复通过，业务/投影/Outbox夹具清零，Discovery Inbox防重事实按策略保留；Product与Finance V9不变，仅Gateway 18080公开。详见`docs/verification/discovery-shop-events.json`。
