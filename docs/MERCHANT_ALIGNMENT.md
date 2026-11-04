# Merchant 服务对齐

2026-11-04核销读取资格已实现：trade专用`GET /internal/v1/merchants/redemption-reader`复用原经营门禁和当前会话注销，已激活核销员可读取本店收入快照，不套用ORDER_READ。使用原merchant.session.verify并限制精确路径/调用者/上下文，独立请求缓存不能提升订单权限。`63ead07`双服务镜像10组VM门禁及旧版回退/恢复后完整复验通过，原52项merchant操作不变，当前53项唯一操作；无新scope、依赖或DDL，详见[商户核销收入](MERCHANT_REDEMPTION_INCOME.md)。

2026-11-04商户订单读取资格已实现：新增只允许trade与既有merchant.session.verify调用的`GET /internal/v1/merchants/order-reader`，复用经营门禁、ORDER_READ和当前会话注销，再返回最小MerchantAuthority。拒绝其他调用方、查询串、正文、XID和幂等键；旧session含义、scope和DDL不变。`16cd7eb`与trade共同完成12组VM门禁、旧版新操作缺失及当前恢复后完整复验，角色/状态/Token注销、停机503恢复、V4/V5与夹具清理均通过。merchant原51项操作不变，当前52项唯一操作，专题与运行OpenAPI已同步，详见[商户订单](MERCHANT_ORDERS.md)。

updatedAt: 2026-11-04
status: 公开参考字典、真实定位、认证、账号资料安全与头像、内部权威会话及订单读取资格、动态门店摘要、公开入驻、批准/驳回及员工域已通过VM验收；阶段9开发中

动态详情前置的只读门店摘要已完成VM验收。`GET /internal/v1/shops/{shopId}/content-summary`使用content独立服务身份和`merchant.shop.content-read`范围，从merchant自有`shop`返回`id/name/typeId/cover/address/score`。它不按经营状态过滤，以保留单体对历史探店动态的展示；不存在门店返回404，供content组装为空。实际服务身份、MySQL、OpenAPI、跨范围拒绝、Gateway隔离及跨版本回退恢复均已通过。

## 当前范围

本子项迁移不需要商户会话的公开参考字典：

| 单体接口 | 微服务归属 | 规则 |
|---|---|---|
| `GET /v1/cities` | merchant | 只返回`status=1`，按`sort,id`升序，字段仅`code,name` |
| `GET /v1/shop-types` | merchant | 全量按`sort`升序，Long ID在HTTP中为字符串 |
| `GET /v1/shop-types/tree` | merchant | 只以`parent_id IS NULL`为根，每个根包含已有排序中的直接子级 |

响应继续使用`code=OK`、`message=操作成功`和`data`。外部入口仍是Gateway的`/api/v1/**`，merchant容器不映射主机端口。OpenAPI operationId保持`CityController_listCities`、`ShopTypeController_list`和`ShopTypeController_tree`。

## 真实定位解析子项（已实现）

`POST /v1/location/context`是公开接口，输入GCJ-02经纬度和可选精度。merchant从启用区县中计算Haversine距离，只返回服务半径内最近区县，再读取启用城市组装城市、区县、标签、原坐标、精度和`READY`状态。坐标越界由Bean Validation返回400；所有服务范围外的坐标返回`LOCATION_CITY_UNSUPPORTED`，城市字典缺失返回500配置错误。

隔离单体与提交`6a2af2d`的VM镜像执行同一组5项真实场景，覆盖必填/范围校验、西宁城北、杭州拱墅和不支持位置，结果逐项相等；微服务28项模块测试零失败零跳过。实际OpenAPI operationId为`LocationController_resolve`，声明200/400/500且安全要求为空；经Gateway/Nacos公开访问通过。证据见`docs/baseline/merchant-location-samples.json`、`docs/verification/merchant-location.json`和`docs/openapi/merchant-deployed.json`。

## 数据与迁移

V1继续定义merchant独占业务表，V2提供可靠事件技术表，V3从单体已接受的开发种子初始化2个城市、6个区县和16个门店分类。V3只用于独立新库引导，不访问单体库；使用固定主键和普通`INSERT`，遇到冲突时失败，以便暴露数据库漂移。

## 未完成范围

商户头像公开编排已完成22项单体基线、VM端到端、两处故障注入、并发与跨版本回滚；员工邀请与员工状态治理已完成33项真实场景、VM Gateway与跨版本回滚，员工子项标记已实现。门店状态治理已完成27项隔离单体基线，微服务实现待完成；点评资格和点评写入仍未实现。入驻批准/驳回已完成18项单体、本地跨服务、VM Gateway与跨版本回滚恢复验收，审核子项标记已实现。公开入驻查询、草稿和提交已完成本地与VM真实链路验收；platform绑定与merchant本地提交之间的后台自动收敛尚未实现。`/v1/merchant/reference/**`依赖商户登录域，不能通过公开接口绕过权限。

## 商户内部权威会话（已实现）

`GET /internal/v1/merchants/session`为platform后续媒体所有权与绑定命令提供商户身份前置校验。调用方必须同时提供Ed25519服务签名、`merchant.session.verify`范围、唯一请求ID、追踪上下文和原商户Bearer；merchant仍从自身会话与`merchant_account`读取当前状态，注销、停用或权限变化必须即时生效。

响应只包含`id`、`role`、`status`、可选`shopId`和固定`permissions`，不返回手机号、密码摘要、Token、昵称或Entity。请求签名绑定方法、精确路径、请求ID、追踪上下文和Bearer；Redis数据库1以65秒nonce拒绝重放，存储不可用时返回503，不把失败降级为有效商户。运行时operationId固定为`InternalMerchantController_session`，Gateway继续拒绝`/internal/**`和`/api/internal/**`。

本地merchant 31项与clients 4项测试通过。提交`1b8be14`的merchant镜像已部署，实际OpenAPI包含18项公开操作和1项内部操作；内部操作声明ServiceIdentity与BearerAuth同时满足，Schema严格为五个最小字段。提交`5a5c6ed`的一次性探针通过真实Nacos/OpenFeign完成注册、权威查询、注销即时失效和Gateway双路径隔离，未发布探针端口。证据见`docs/verification/merchant-internal-feign.json`和`docs/openapi/merchant-deployed.json`。

该能力是platform媒体所有权校验的前置条件。platform临时媒体、申请媒体内部命令、merchant公开入驻、头像准备/释放及merchant公开头像更新均已完成VM验收。

## 商户认证子项（已实现）

本子项保持单体的六个认证接口：发送登录/注册验证码、短信登录、注册、密码登录、当前账号和退出；同时接入两个必须登录的merchant参考字典接口。使用独立`merchant` Sa-Token登录类型和Redis数据库1，消费者Token不能进入商户域。密码仍使用BCrypt，验证码两分钟有效且只能使用一次，发送间隔60秒；密码失败按手机号与可信客户端地址在15分钟内限制5次。

Gateway客户端地址只有在HMAC证明、请求绑定、时间窗和Redis重放校验都通过后才用于密码失败计数。账号角色、状态、门店摘要、是否可接受邀请和权限仍从merchant权威表即时计算；没有为未实现门店或入驻能力返回占位成功。

隔离单体真实MySQL/Redis与VM微服务均执行同一组28项场景并逐项一致，证据为`docs/baseline/merchant-auth-samples.json`和`docs/verification/merchant-auth.json`。微服务20项merchant测试零失败零跳过，服务边界检查通过。部署后的11项OpenAPI路径、operationId、响应状态和公开/受保护安全声明均与基线一致；只有Gateway公开18080。

入口地址负向验收另确认：直连merchant伪造内部地址证明返回401；从Gateway连续更换`Forwarded`、`X-Forwarded-For`、`X-Real-IP`及伪造内部证明仍进入同一密码失败桶，第五次返回429。证据见`docs/verification/merchant-gateway-address.json`。

## 商户账号资料与安全子项（已实现）

本子项迁移`GET /v1/merchant/account/profile`、昵称修改、换号验证码与换号、改密验证码与改密六项能力。完整手机号只在已认证的本人资料接口返回；角色、状态、中文标签和门店摘要继续读取merchant权威数据。昵称去除首尾空白后检查2至64字符并拒绝同值更新。

换号和改密继续使用两分钟验证码、60秒发送限制、BCrypt当前密码校验、数据库行锁和旧值条件更新。成功提交后才注销该账号的全部merchant会话；错误密码、错误验证码或事务失败不提前注销。账号版本随成功修改递增，重复手机号仍由唯一约束和稳定409错误保护。

隔离单体与提交`900b570`的VM镜像均执行同一组28项真实MySQL/Redis场景，覆盖完整资料、昵称规范、验证码限流、错误优先级、换号/改密与提交后会话失效，结果逐项相等；证据不保存手机号、密码或Token。微服务26项模块测试零失败零跳过。

部署后的17项merchant公开操作已核对实际OpenAPI，其中本子项六项operationId、200/204/400/401/500响应集合与Bearer安全声明均符合单体基线。账号安全修改成功后旧会话真实返回401，旧手机号或旧密码不能重新登录。证据见`docs/verification/merchant-account.json`和`docs/openapi/merchant-deployed.json`。

头像接口已实现。platform把绑定拆为“准备新头像”和“merchant提交后释放旧头像”两个幂等内部命令；merchant使用账号级Redis令牌锁，把账号引用更新与`MerchantAvatarChanged` Outbox放进同一本地事务，并在释放成功后复用`command_deduplication`保存回执。VM已验证准备后中断、本地提交后中断、并发替换及跨版本回滚；merchant不会直接写platform库，也不会仅凭mediaId更新`avatar_media_id`。证据见`docs/verification/merchant-avatar.json`与`merchant-avatar-recovery.json`。

## 真实验收

2026-10-14以提交`f85e771`构建不可变镜像并定向部署到VM。`roamly_merchant`从V1迁移到V3，行数为城市2、区县6、分类16；三个接口经真实Gateway和Nacos逐字段验证。实际OpenAPI、Knife4j、operationId、公开安全声明及200/400/500响应均通过。merchant没有主机端口，整套环境仍只有Gateway公开18080；identity、platform与merchant保持健康。证据见`docs/verification/merchant-reference.json`和`docs/openapi/merchant-deployed.json`。

## 验收门槛

- merchant模块测试、编译和依赖树无冲突；
- 空库按V1、V2、V3迁移，表数量、种子数量、索引和唯一约束正确；
- VM只公开Gateway 18080，通过Gateway逐字段比对三个接口；
- 实际`/v3/api-docs`、`/doc.html`、operationId、200/400/500响应声明与公开无鉴权语义正确；
- 既有identity、platform与基础设施容器保持健康。


## content 动态位置解析前置（已实现）

新增 `GET /internal/v1/content/post-placement`，范围固定为 `merchant.post.placement`。普通动态使用启用城市字典校验用户城市，坐标完整时复用现有定位解析；探店动态只接受 `ACTIVE` 门店，并返回门店权威城市、区县和地址。content 不复制城市、区县或门店事实，也不在本地重算状态。源码、签名客户端和单元测试通过；VM已验证普通城市、活动门店、权威城市区县与地址、错误分区、Nacos/Feign和完整更新链路，状态为“已实现”。

## content 城市筛选权威查询（已实现）

新增`GET /internal/v1/cities/{cityCode}/content-availability`，只返回启用城市代码并使用独立`merchant.city.content-read`范围。未知或停用城市返回`404/CITY_NOT_FOUND`，不使用发帖位置接口的默认城市回退规则。接口只读merchant自有`city`，不接收外部Bearer、Seata上下文或幂等命令头。v3 content服务身份同时保留v1/v2受信公钥以支持旧镜像回滚；本地clients 23项和merchant 141项通过。VM镜像`bb48e9b`已验证实际OpenAPI、启用/缺失城市、跨范围拒绝、Gateway隔离和既有领域回归；回退`3cf503f`确认新路径不存在，恢复后路径重新受签名保护且业务行数、健康状态和端口隔离不变。本子项标记“已实现”。
