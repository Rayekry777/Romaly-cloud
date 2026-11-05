# 店铺发现投影与公开查询对齐

2026-11-05状态：开发中。目标公开接口为`GET /v1/shops/discovery`，保持单体`discoverShops`的参数、错误码、响应结构、筛选、计分、排序与分页业务结果；处理方式改为discovery自有已提交投影，严禁运行时跨库Join、共享Entity或以同步读取外域数据库代替投影。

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

本地实现进度（2026-11-05）：独立Boot读取应用、V3三张投影/检查点表、匿名公开Controller、自有投影SQL、merchant城市/分类/定位最小引用、独立`merchant.discovery.reference-read`签名范围、Knife4j/OpenAPI已落地；13项服务、迁移契约、签名Filter/Controller和随机端口测试通过。查询不访问外域数据库，可售金额缺失时失败关闭。

当前未验证：V3真实MySQL执行、完整领域事件、Broker消费、历史bootstrap、增量checkpoint、全量重建、真实投影数据、VM部署、跨版本回滚和阶段21全量单体对比。由于投影初始为空且尚无填充链路，本接口继续保持“开发中”。
