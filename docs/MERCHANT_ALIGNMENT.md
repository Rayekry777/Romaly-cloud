# Merchant 服务对齐

updatedAt: 2026-10-14
status: 公开参考字典与认证子项已实现；阶段9开发中

## 当前范围

本子项迁移不需要商户会话的公开参考字典：

| 单体接口 | 微服务归属 | 规则 |
|---|---|---|
| `GET /v1/cities` | merchant | 只返回`status=1`，按`sort,id`升序，字段仅`code,name` |
| `GET /v1/shop-types` | merchant | 全量按`sort`升序，Long ID在HTTP中为字符串 |
| `GET /v1/shop-types/tree` | merchant | 只以`parent_id IS NULL`为根，每个根包含已有排序中的直接子级 |

响应继续使用`code=OK`、`message=操作成功`和`data`。外部入口仍是Gateway的`/api/v1/**`，merchant容器不映射主机端口。OpenAPI operationId保持`CityController_listCities`、`ShopTypeController_list`和`ShopTypeController_tree`。

## 数据与迁移

V1继续定义merchant独占业务表，V2提供可靠事件技术表，V3从单体已接受的开发种子初始化2个城市、6个区县和16个门店分类。V3只用于独立新库引导，不访问单体库；使用固定主键和普通`INSERT`，遇到冲突时失败，以便暴露数据库漂移。

## 未完成范围

商户账号资料与安全修改、入驻申请与审核、员工邀请、门店状态治理、区县接口、点评资格和点评写入仍未实现。`/v1/merchant/reference/**`依赖商户登录域，不能通过公开接口绕过权限。

## 商户认证子项（已实现）

本子项保持单体的六个认证接口：发送登录/注册验证码、短信登录、注册、密码登录、当前账号和退出；同时接入两个必须登录的merchant参考字典接口。使用独立`merchant` Sa-Token登录类型和Redis数据库1，消费者Token不能进入商户域。密码仍使用BCrypt，验证码两分钟有效且只能使用一次，发送间隔60秒；密码失败按手机号与可信客户端地址在15分钟内限制5次。

Gateway客户端地址只有在HMAC证明、请求绑定、时间窗和Redis重放校验都通过后才用于密码失败计数。账号角色、状态、门店摘要、是否可接受邀请和权限仍从merchant权威表即时计算；没有为未实现门店或入驻能力返回占位成功。

隔离单体真实MySQL/Redis与VM微服务均执行同一组28项场景并逐项一致，证据为`docs/baseline/merchant-auth-samples.json`和`docs/verification/merchant-auth.json`。微服务20项merchant测试零失败零跳过，服务边界检查通过。部署后的11项OpenAPI路径、operationId、响应状态和公开/受保护安全声明均与基线一致；只有Gateway公开18080。

入口地址负向验收另确认：直连merchant伪造内部地址证明返回401；从Gateway连续更换`Forwarded`、`X-Forwarded-For`、`X-Real-IP`及伪造内部证明仍进入同一密码失败桶，第五次返回429。证据见`docs/verification/merchant-gateway-address.json`。

## 真实验收

2026-10-14以提交`f85e771`构建不可变镜像并定向部署到VM。`roamly_merchant`从V1迁移到V3，行数为城市2、区县6、分类16；三个接口经真实Gateway和Nacos逐字段验证。实际OpenAPI、Knife4j、operationId、公开安全声明及200/400/500响应均通过。merchant没有主机端口，整套环境仍只有Gateway公开18080；identity、platform与merchant保持健康。证据见`docs/verification/merchant-reference.json`和`docs/openapi/merchant-deployed.json`。

## 验收门槛

- merchant模块测试、编译和依赖树无冲突；
- 空库按V1、V2、V3迁移，表数量、种子数量、索引和唯一约束正确；
- VM只公开Gateway 18080，通过Gateway逐字段比对三个接口；
- 实际`/v3/api-docs`、`/doc.html`、operationId、200/400/500响应声明与公开无鉴权语义正确；
- 既有identity、platform与基础设施容器保持健康。
