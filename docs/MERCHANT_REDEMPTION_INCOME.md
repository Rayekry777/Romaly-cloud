# 商户核销收入明细对齐

2026-11-04状态：开发中。基线为单体`VoucherRedemptionServiceImpl.income/incomeOf/operator`、公开商户经营拦截器及`MerchantRedemptionController.income`。

- 公开`GET /v1/merchant/redemptions/{id}/income-breakdown`，operationId保持`getMerchantRedemptionIncomeBreakdown`，合法ID转换沿用IdUtils；非法ID400 INVALID_ID，缺失与跨店统一404 REDEMPTION_NOT_FOUND。
- merchant新增只允许roamly-trade及现有merchant.session.verify范围签名访问的`GET /internal/v1/merchants/redemption-reader`。内部operationId遵守merchant现有规则`InternalMerchantController_redemptionReader`；不改旧session/order-reader或新增scope。新入口与订单入口同样拒绝查询串、正文、XID、幂等键和非trade调用者，原nonce防重放保持。
- 经营门禁在Controller ID解析前执行；所有者复用账号/门店状态和当前Token注销。已激活TENANT/MANAGER/VERIFIER均可查询本店；不要求ORDER_READ或FINANCE_READ，与单体operator规则一致。同次请求中核销资格与订单资格使用独立缓存，不能互相提升权限。
- trade只按`id+shop_id`读取voucher_redemption中的saleAmount、merchantSubsidyAmount、platformDiscountAmount、customerPaidAmount、serviceFeeBaseAmount、serviceFeeRateBps、serviceFeeAmount、estimatedIncomeAmount。空金额按原规则为零；不重算费率或收入，不把撤销记录归零，不读取当前商品、用户券、退款、账本或结算。
- 无DDL、新依赖、scope、网关或单体改动，merchant V4/trade V5保持；不进入Seata或任何数据库写事务，不写审计/Outbox。MVC配置继续延迟解析Feign依赖，发布先merchant后trade，回退反向。
- 核销列表/详情的退款、结算和可撤销标志仍未实现，后续需finance受限权威查询，不能用投影推断。本子项完成不代表全部核销查询迁移完成。

本地验证：`mvn --no-transfer-progress -pl roamly-merchant,roamly-trade -am test`通过infrastructure 33项（7项环境跳过）、clients 47项、merchant 164项、trade 180项，共424项零失败。覆盖核销员读取、独立请求缓存不提升订单权限、签名与专用路径绑定、两读取入口的调用者/scope/上下文/防重放、非法ID/前置授权、八项快照不重算；原订单查询及延迟初始化回归保持通过。Python语法、服务数据归属与Git差异检查通过，无新依赖。

待VM验收：实际OpenAPI/UI、真实门店范围/状态/注销、快照只读和故障恢复、旧版回退与当前恢复后完整复验、数据边界及夹具清理。完成前保持开发中。
