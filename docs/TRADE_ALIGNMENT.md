# Trade 业务对齐记录

本文记录阶段14开始后的交易域迁移边界。公开契约以运行时 OpenAPI 为准，订单与用户券结构以 trade Flyway 为准。

## 当前状态

`POST /v1/voucher-products/{productId}/order-confirmations`处于“开发中”。本地实现和测试已完成，尚未经过虚拟机真实 Gateway、Nacos、MySQL 和依赖故障验收，因此不能标记“已实现”。正式创建订单、库存预占、15分钟延迟关单、支付、发券、核销和撤销均未包含在本切片。

## 单体基线

- 请求仍为`VoucherOrderCreateDTO`，`quantity`必填且范围为1至99。
- 成功仍返回`Result<VoucherOrderConfirmationVO>`，业务ID按字符串输出。
- 确认动作不写订单、不占库存，不要求`Idempotency-Key`。
- 先校验消费者会话，再读取商品和门店当前权威状态。
- 商品必须审核通过、销售中、库存大于0，并处于销售时间窗口；门店必须为`ACTIVE`。
- 单次最大数量为99、商品限购量和当前库存三者的最小值。
- 历史占用量只统计`PENDING_PAYMENT`和`PAID`订单；存在`EXPIRED`或`REFUNDED`用户券的订单不再占用限购。
- 总价、商户补贴和平台优惠均按每份金额乘数量计算；实付额为总价减两类优惠，支付截止时间为服务时间后15分钟。

## 微服务处理边界

trade是唯一编排方。它通过消费者Bearer调用identity会话接口，通过`product.trade.read`读取商品购买快照，通过新增`merchant.shop.trade-read`读取仅含门店ID的营业确认，再从自身`voucher_order`和`user_voucher`汇总历史限购事实。三个内部调用分别使用专用Ed25519身份，禁止携带外部Bearer到product或merchant，也不传播`TX_XID`和幂等键。

本切片不启动本地或Seata事务包裹远程调用。trade只执行一条本库只读汇总SQL；任一身份、商品或门店权威依赖不可用时明确返回503，不使用缓存或投影作购买判断。

## 本地验证

- infrastructure：32项，7项环境测试跳过。
- clients：34项，新增真实HTTP签名的`ShopTradeClientRuntimeTest`。
- merchant：149项，新增trade专用门店scope和营业状态测试。
- trade：11项，覆盖成功金额、限购、销售状态、金额溢出、折扣、SQL口径、Controller响应和校验错误。
- `mvn -pl roamly-merchant,roamly-trade -am test`与相关聚合编译通过。
- 依赖树确认trade只经`roamly-clients`引入Spring Cloud OpenFeign 5.0.3和Feign 13.6.1，未出现同组件多版本。

## 待验收

- 实际消费者登录和Gateway公开路径。
- identity、product、merchant三套最小权限签名及Nacos发现。
- 真实trade历史订单/用户券限购SQL和零写入断言。
- 401、400、404、409、503与单体响应对齐。
- 实际`/v3/api-docs`、`/doc.html`和外部`/internal/**`隔离。
- 三个依赖分别停机时失败关闭、旧镜像回滚和当前镜像恢复。

