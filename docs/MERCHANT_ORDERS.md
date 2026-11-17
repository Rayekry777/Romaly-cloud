# 商户订单列表对齐

2026-11-04状态：已实现。基线为单体`MerchantOrderServiceImpl.list/toOrder`、`MerchantAuthServiceImpl.assertRequestAllowed/requirePermission`及公开商户拦截器。

- 保留`GET /v1/merchant/orders`与`listMerchantOrders`，默认page=1/size=20，最大100。状态支持六种订单状态、大小写及首尾空格归一；空白不筛选，REFUNDING仅精确状态，不使用消费者售后聚合条件。
- merchant新增`GET /internal/v1/merchants/order-reader`，仅接受已信任roamly-trade及既有merchant.session.verify范围。服务签名绑定唯一Bearer、请求ID、trace及精确路径；拒绝查询串、正文、XID、幂等键和其他调用者，nonce保持原65秒防重放。trade仅为此GET安装前置拦截器，保留单体“经营门禁先于Controller参数绑定/校验”的顺序，同一次请求内缓存权威结果，Service仍显式要求权限。
- 该入口复用原经营门禁、ORDER_READ和权威会话摘要，停用账号/门店/缺失门店会注销当前商户Token；其他未激活账号403，TENANT/MANAGER允许，VERIFIER/VISITOR403。trade不复制固定角色权限目录，也不接受客户端指定门店范围；只接受已激活、有ORDER_READ且门店活动的有效回执。
- trade只透传明确白名单业务状态码：401 UNAUTHORIZED；403 MERCHANT_ACCOUNT_DISABLED/MERCHANT_SHOP_SUSPENDED/MERCHANT_ACTIVATION_REQUIRED/MERCHANT_FORBIDDEN；409 MERCHANT_SHOP_NOT_FOUND。签名或scope拒绝、旧merchant缺接口、超时和未知错误统一503，不伪装成无数据。
- trade仅查询自有voucher_order，WHERE绑定权威shop_id和可选status，先COUNT再按create_time DESC,id DESC分页，偏移使用Long。返回原紧凑摘要：历史标题/金额、零补贴、取消时间仅CANCELED有值，封面/券型/来源等扩展字段为空，不读取用户资料、product或finance，也不自动关单或刷新券状态。
- 无DDL、新依赖、scope或网关调整，merchant V4/trade V5保持。服务发布先merchant后trade，回退先trade后merchant；其他使用旧session入口的业务不受本次专用门禁影响。单体本轮无需改动，既有经营门禁和查询规则保持。

本地验证：`mvn --no-transfer-progress -pl roamly-merchant,roamly-trade -am test`最终通过infrastructure 33项（7项环境跳过）、clients 46项、merchant 162项和trade 172项，共413项零失败。覆盖专用签名、精确调用者/scope/上下文/重放门禁、ORDER_READ及注销、前置授权顺序、回执与错误白名单和分页语义；Python语法及服务归属检查通过。无依赖变动，沿用已验证BOM。

VM验收：`16cd7eb`双服务镜像完成12组门禁及旧版健康回退/两个新操作缺失和当前恢复后完整复验。涵盖商户域与消费者域隔离、TENANT/MANAGER可读、VERIFIER/VISITOR/PENDING拒绝、未认证和无权访问先于非法分页、数据库3819拒绝非法绑定、两门店隔离/客户端无法指定范围、24条同时间记录稳定分页/默认20/精确COUNT、六状态精确筛选及极大页、25字段与历史零补贴摘要、实时角色/状态、两种账号停用来源/门店停用/门店缺失及当前Token注销、账号删除、merchant停机503及恢复、运行OpenAPI/UI/Schema、Bearer单独调用内部401、Gateway内部404、V4/V5和trade跨merchant库1142拒绝。

每个查询前后比对六类业务事实，业务数据不写入；订单、券、核销、Outbox、商户账号、门店和跨域消费者共七类夹具均清零。23组件就绪、只读根及Gateway唯一18080保持，其他七应用容器ID保持。运行OpenAPI已导出且两份各自一致：merchant原51项/trade原25项操作逐项不变，当前各为52/26项唯一操作；新内部ID按merchant原规则为`InternalMerchantController_orderReader`，公开ID为`listMerchantOrders`。证据见`docs/verification/merchant-orders.json`及两服务部署记录。

IDEA沿用merchant/trade现有开发配置；通过Gateway用已有TENANT/MANAGER商户Bearer调用`GET /api/v1/merchant/orders`，默认size=20，状态支持六种原订单值。无需客户端提供shopId；验收临时账号已经清理。无依赖升级、配置或DDL变化；全量运行单体对比、进程强杀、断电、多实例竞争和TLS仍留阶段21/22。

实施期间首轮VM启动暴露MVC配置构造器提前创建Feign客户端，导致mvcResourceUrlProvider循环初始化；两服务由脚本自动回退上一健康镜像，未进入业务夹具阶段。已改为延迟解析前置门禁依赖，并新增“MVC初始化不创建Feign依赖”回归；不启用全局循环引用或改变授权顺序，最终镜像完整验收通过。

修复后`mvn -pl roamly-trade -am test -Dtest=MerchantOrder* -Dsurefire.failIfNoSpecifiedTests=false`通过clients 1项与trade 9项，共10项专项零失败；相关模块编译通过。

第二次VM两服务启动健康，但探针插入“ACTIVE租户无门店”夹具被既有chk_merchant_role_binding约束拒绝，脚本清理已插入夹具并恢复旧镜像。探针改用合法VISITOR/PENDING来验证未激活拒绝，并单独确认3819约束阻止非法绑定；状态切换原子维护角色/绑定和停用时间，未修改或关闭数据库约束。非法历史摘要分支继续由本地测试覆盖，修正后整组VM门禁通过。

后续探针通过门店分页、角色和账号停用注销，但门店停用夹具遗漏suspended_at/suspension_reason而被chk_shop_suspension拒绝；已按原迁移中的全部账号/门店CHECK核对并原子维护停用与恢复字段，同时输出不含凭据的已完成门禁说明。未修改服务源码或数据库约束，失败后清理夹具并回退，修正后完整复验通过。

业务与merchant停机恢复门禁随后全部通过，实际OpenAPI检查发现merchant既有自定义器固定使用Controller_方法名。新内部操作声明与探针统一为`InternalMerchantController_orderReader`，公开trade操作仍为`listMerchantOrders`；不改变merchant既有操作ID或业务逻辑。merchant compile通过后重新部署，最终完整回退恢复验收通过。
