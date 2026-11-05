# 公开门店查询对齐

状态：开发中。2026-11-05已新增公开入口、最小内部契约与本地测试；本地六模块聚合编译及26项专项全部通过，待VM验收，不据此宣称discovery投影或阶段21完成。

## 接口与数据边界

| 接口 | 当前职责 | 公开字段 |
| --- | --- | --- |
| `GET /v1/shops` | merchant本库筛选、排序、计数和分页，必要时同步product查询真实商品关联 | `Result<PageResult<ShopVO>>` |
| `GET /v1/shops/{shopId}` | merchant本库读取当前ACTIVE门店及可选距离 | `Result<ShopVO>` |
| `GET /internal/v1/products/{productId}/applicable-shops` | product本库按商品主键读取原始`shop_id` | `ProductShopApplicability(productId,shopId)` |

`ShopVO`保持14字段：`id,name,typeId,images,area,address,longitude,latitude,avgPrice,sold,comments,score,openHours,distance`。ID是字符串，`avgPrice`继续元、`score`继续原十分制整数；图片逗号串、可空数值和营业时间不重写。缺失/停用门店均返回404 `SHOP_NOT_FOUND`。不公开商户账号、员工、Token或经营内部配置。

不新增业务表、迁移或跨库Join。内部nonce复用product自有`command_deduplication`的持久化防重放记录；不读取trade/finance或过期投影。

## 必须保留的规则

- `cityCode`必填且匹配`^[A-Za-z0-9_-]{1,16}$`；完整经纬度先调用既有`LocationService.resolve`覆盖城市，之后才解析分类与商品ID。单边坐标交由Service报`INCOMPLETE_COORDINATES`；城市不存在/未开放优先返回`CITY_NOT_FOUND`。
- 分类是精确`type_id`，不自动包含子分类；关键词trim后保留MySQL `LIKE`的`%`、`_`通配语义。空白`productId`忽略，空白`typeId`仍为400 `INVALID_ID`。
- 商品适用口径精确对应原单体`EXISTS(voucher_product.id=? AND voucher_product.shop_id=s.id)`。不附加商品审核、上下架、删除标志、时间、库存或门店分类推断。商品不存在返回空关联，公开列表`total=0`，不是404。
- merchant先确认本域完整候选是否为空；空候选不调用product。非空候选且有商品条件时同步查权威关联，再把关联门店加入相同数据库筛选条件，完成总数与分页。不可用、错配响应或非法ID为503 `PRODUCT_AUTHORITY_UNAVAILABLE`，不当作商品不存在。
- 默认`POPULAR`，page=1、size=10（1至100）；`DISTANCE`需完整坐标。排序分别为`distance ASC,id ASC`、`score DESC,id ASC`、`sold DESC,comments DESC,id ASC`。先筛选排序再分页，total来自完整筛选；offset以long计算，合法大页保留total并返回空items。单体对应溢出问题由主任务同步修复。
- 列表继续`ST_Distance_Sphere(POINT(s.x,s.y),POINT(longitude,latitude))`，详情继续半径6,371,000米的Haversine。两者原始算法不同，不能统一。无定位distance为空；详情历史缺失坐标时距离仍为0。
- 两个公开接口均无需登录，非法外部Bearer不改变公开读取结果；内部接口不接受外部Bearer、Seata XID、业务幂等键、query或body。

## 内部安全与配置

内部能力使用独立scope `product.shop-applicability.read`，只信任`roamly-merchant`，audience=`roamly-product`。使用Ed25519绑定方法、精确路径、requestId、traceparent和空正文；product持久化claim nonce，重复401、防重放存储不可用503。Feign禁止自动重试与请求日志，2秒连接/3秒读取超时。

配置形状见`deploy/public-shops.env.example`。merchant独立私钥变量为`RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_PRIVATE_KEY`，keyId和caller独立；product只接收`RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_TRUSTED_KEYS`公钥目录。真实值由受限环境提供，仓库无密钥默认值。`RAY_PRODUCT_SHOP_APPLICABILITY_URL`可选；留空使用Nacos服务名发现。

入口实现：`com.ray.controller.ShopController`、`PublicShopService`、`PublicShopRepository`、`PublicShopProductAuthority`；内部实现：`InternalProductShopApplicabilityController/Filter`与`ProductShopApplicabilityService`；客户端：`ProductShopApplicabilityClient/Configuration`。

## 验收

本地专项包含Service错误顺序、定位覆盖、空商品/空本域候选、503失败关闭、LIKE通配、稳定排序、long offset、nullable字段、14字段/字符串ID、真实HTTP Feign签名与不重试、nonce重放/存储失败、跨scope拒绝、实际`/v3/api-docs`与`/doc.html`运行时契约。

2026-11-05执行：`mvn -B -pl roamly-merchant,roamly-product -am -Dtest=PublicShop*Test,ShopControllerTest,ProductShopApplicability*Test,InternalProductShopApplicabilityFilterTest -Dsurefire.failIfNoSpecifiedTests=false test`，BUILD SUCCESS；clients 2、merchant 16、product 8项，无失败/错误/跳过。`git diff --check`通过。OpenAPI隔离测试仅关闭其自身Seata自动配置，不连接数据库或真实TC；真实Seata能力不属于此只读批次。

待VM：以真实MySQL验证ST_Distance_Sphere数值、排序/关键词/商品过滤后total分页与城市隔离；Gateway两个精确GET路由、内部路径外部拒绝；真实product不可用503、无商品条件不依赖product；独立scope信任配置、实际OpenAPI导出、已验证SHA部署回滚。未完成VM前保留“开发中”。
