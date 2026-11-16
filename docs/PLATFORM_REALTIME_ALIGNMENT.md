# platform 管理端实时能力对齐（开发中）

## 票据与建连边界（已实现）

本切片迁移单体的两条公开接口：`POST /v1/admin/event-tickets`和`GET /v1/admin/events`。公开路径、响应结构、字符串ID、30秒有效期、一次性消费、SSE `connected`事件、错误码和鉴权顺序保持一致。Gateway仍是唯一外部入口，`/internal/**`不对外转发。

## 处理流程

1. 票据签发入口先用管理员Bearer调用identity当前会话权威接口；强制改密、停用或无效会话直接拒绝。
2. platform生成32位小写十六进制票据，在独占Redis数据库2保存30秒，值仅为管理员ID。
3. SSE入口不接收Bearer，先用Redis `GETDEL`原子消费票据；缺失、过期、损坏或重复消费统一返回`EVENT_TICKET_INVALID`。
4. 消费后platform以服务身份调用identity按ID授权接口，重新读取账号当前状态、角色和权限。账号已停用返回401，依赖不可用返回503，不降级为成功。
5. platform注册无服务端超时的SSE连接，发送名为`connected`、数据为`{"type":"CONNECTED"}`的初始事件，并每25秒发送注释心跳。

## 数据和安全规则

- 不新增MySQL表或Flyway；票据不是业务事实。
- 票据不保存Bearer、服务签名、权限快照、密码或个人资料。
- identity按ID接口复用`identity.admin.verify`范围，拒绝外部Authorization，并继续执行服务签名、防重放和调用方范围检查。
- Redis故障返回`REALTIME_SERVICE_UNAVAILABLE`；identity故障返回`ADMIN_AUTH_SERVICE_UNAVAILABLE`。
- SSE只提供刷新提示，不参与业务状态推进，不作为任何权限、资金或交易判断依据。

## RocketMQ到本实例SSE投递（已实现）

- platform使用独立`roamly-platform-realtime`账号和消费组读取物理Topic `roamly-realtime-event`，账号不得发布消息或读取其他Topic/Group。
- 消费者只接受六种单体刷新事件，并固定校验生产者：merchant只能产生`MERCHANT_REVIEWED`，trade只能产生支付与核销事件，finance只能产生退款与结算事件。
- `event_consumption`以`roamly-platform-realtime + eventId`去重；解析、生产者或ID格式错误时有限重试，达到上限后保留原body和eventId进入`roamly-dead-letter`。
- SSE继续输出单体的`eventId/type/resourceId/shopId/requiredPermission/occurredAt`结构；业务ID保持字符串。权限判断使用identity当前返回的固定权限码，响应中的`requiredPermission`保持单体公开值。
- 本地9项新增测试覆盖权限过滤、断线移除、信封与生产者校验、Inbox交接、死信和响应字段；platform全量53项通过。VM镜像`63763a8`完成独立ACL账号、真实Topic、Gateway SSE、字段结构、大整数ID、Inbox提交、重复eventId去重、容器健康和端口隔离共9项检查。本段已实现；业务生产与跨实例分发分别由后续子项补齐。

## 当前未包含

其他业务域Outbox生产刷新事件及二维码接口均不在本切片。业务刷新提示的跨实例分发和merchant WebSocket已由后续子项实现；其余能力必须分别完成代码、故障恢复和VM验收后才能标记实现。

## 管理员会话跨实例失效（已实现）

已加入Redis Pub/Sub瞬时扇出。identity失效事实仍经Outbox、RocketMQ和platform Inbox可靠处理；消费实例随后发布最小Redis通知，所有存活platform实例使用独立HMAC验签后各自关闭本地连接。发布失败或零订阅者会触发MQ重试，重复通知的断连操作幂等。Redis不保存Token、权限快照或业务状态；密钥由部署脚本一次性生成并以0600文件挂载。相关聚合编译、9项定向测试及platform相关57项测试通过；两个真实platform实例完成14项VM检查，伪造消息不关闭连接，真实注销关闭两边连接且Inbox仍为一条。临时副本已删除，主实例健康。Redis整体停机未直接注入；业务刷新跨实例分发已由下述子项实现。

## 业务刷新跨实例分发（已实现）

六类实时刷新事件已接入第二个签名Redis频道。RocketMQ与共享Inbox继续提供持久重试和全局一次消费事实；Redis只向当前存活实例扇出展示提示。每个实例按eventId保留10分钟去重窗口，重复MQ修复发布不会让同一连接重复刷新。权限码仍由事件类型固定映射，不信任Redis载荷提供权限。实现提交`8756c55`通过15项定向测试、infrastructure 28项（7项跳过）、clients 15项、platform 60项（17项跳过）和聚合打包；同SHA镜像部署后完成14项双实例VM检查，覆盖两个订阅者、伪造签名拒绝、两边精确字段、FINANCE角色权限拒绝、共享Inbox单行、重复MQ消息双边去重、日志与端口隔离。临时副本已删除，主实例健康且仅Gateway公开18080。Redis整体停机未直接注入。

## merchant WebSocket（已实现）

platform承载单体兼容的`GET /v1/merchant/ws`。握手不直接信任Gateway身份头，而是把原商户Bearer、请求ID和追踪上下文交给签名Feign，同步查询merchant当前账号状态和shopId；仅`ACTIVE`且有门店的账号注册本地连接。连接后保持`CONNECTED`与`PING/PONG`结构，格式错误的文本仍返回`MESSAGE_INVALID`。跨实例刷新Redis订阅者在本地去重后，同时向管理SSE和事件shopId对应的商户WebSocket投递同一刷新结构。Gateway仅对`GET`、精确路径和`Upgrade: websocket`组合建立路由，并将HTTP、HTTPS或服务发现目标转换为`ws`、`wss`或`lb:ws`。Spring WebSocket 7.0.9依赖树、Gateway 4项、platform 65项（17项跳过）、infrastructure 28项（7项跳过）、clients 15项及聚合打包通过。

platform与Gateway镜像`7b880d4`完成既有回归和17项真实VM检查。两个兼容路径、CONNECTED、PING/PONG、无Token连接关闭和停用账号新握手拒绝均通过；同店账号连接两个实例后均收到精确刷新，异店连接没有收到，重复MQ消息不会重复推送且共享Inbox保持一条。受限日志无商户Token，临时副本已清理，正式服务健康且仅Gateway公开18080。已建立连接不会在账号后来停用时主动关闭，这与单体握手期校验一致；连接收到的仍只是回查提示，所有业务命令继续同步校验权威状态。证据见`merchant-websocket.json`。

2026-11-16当前Gateway复验已完成：所有握手携带独立请求ID和合法W3C追踪上下文；`dcf92a1`兼容路径、CONNECTED、PING/PONG、无Token和停用账号拒绝均通过。主Platform与临时同镜像副本同时连接同一门店，另一个门店保持隔离；真实RocketMQ刷新在两实例各精确投递一次，重复eventId未二次投递且共享Inbox仍为一行。17项检查还覆盖非Upgrade/额外路径拒绝、受限日志无Token、临时副本删除、测试账号/门店按精确ID清理和唯一18080端口。管理SSE另以当前Gateway完成10项复验，管理员夹具由`ExitStack`在成功或异常退出时按精确ID删除，Gateway与Platform证据原子更新。公开协议、业务状态和数据库结构均未改变；证据见`merchant-websocket.json`与`platform-realtime.json`。

## 验收门槛

本地需通过identity、clients和platform相关测试、依赖树、编译及实际OpenAPI检查。VM需验证真实Gateway签发和建连、Redis DB2隔离与TTL、票据只含管理员ID、重复/过期拒绝、签发后停用拒绝、内部路径隔离、容器健康和仅Gateway公开18080。本地identity真实依赖51项和platform真实依赖17项已通过。identity和platform镜像`1e83907`完成13项票据与建连检查；platform镜像`63763a8`完成9项RocketMQ到本实例SSE检查；`03e1d03`完成14项签名Redis双实例会话失效检查；`8756c55`完成14项签名Redis双实例业务刷新检查。证据分别为`admin-sse.json`、`platform-realtime.json`、`platform-session-fanout.json`和`platform-realtime-fanout.json`。未包含能力继续保持未实现。
