# 商户核销收入明细对齐

2026-11-04状态：已实现。基线为单体`VoucherRedemptionServiceImpl.income/incomeOf/operator`、公开商户经营拦截器及`MerchantRedemptionController.income`。

- 公开`GET /v1/merchant/redemptions/{id}/income-breakdown`，operationId保持`getMerchantRedemptionIncomeBreakdown`，合法ID转换沿用IdUtils；非法ID400 INVALID_ID，缺失与跨店统一404 REDEMPTION_NOT_FOUND。
- merchant新增只允许roamly-trade及现有merchant.session.verify范围签名访问的`GET /internal/v1/merchants/redemption-reader`。内部operationId遵守merchant现有规则`InternalMerchantController_redemptionReader`；不改旧session/order-reader或新增scope。新入口与订单入口同样拒绝查询串、正文、XID、幂等键和非trade调用者，原nonce防重放保持。
- 经营门禁在Controller ID解析前执行；所有者复用账号/门店状态和当前Token注销。已激活TENANT/MANAGER/VERIFIER均可查询本店；不要求ORDER_READ或FINANCE_READ，与单体operator规则一致。同次请求中核销资格与订单资格使用独立缓存，不能互相提升权限。
- trade只按`id+shop_id`读取voucher_redemption中的saleAmount、merchantSubsidyAmount、platformDiscountAmount、customerPaidAmount、serviceFeeBaseAmount、serviceFeeRateBps、serviceFeeAmount、estimatedIncomeAmount。空金额按原规则为零；不重算费率或收入，不把撤销记录归零，不读取当前商品、用户券、退款、账本或结算。
- 无DDL、新依赖、scope、网关或单体改动，merchant V4/trade V5保持；不进入Seata或任何数据库写事务，不写审计/Outbox。MVC配置继续延迟解析Feign依赖，发布先merchant后trade，回退反向。
- 核销列表/详情的退款、结算和可撤销标志仍未实现，后续需finance受限权威查询，不能用投影推断。本子项完成不代表全部核销查询迁移完成。

本地验证：`mvn --no-transfer-progress -pl roamly-merchant,roamly-trade -am test`通过infrastructure 33项（7项环境跳过）、clients 47项、merchant 164项、trade 180项，共424项零失败。覆盖核销员读取、独立请求缓存不提升订单权限、签名与专用路径绑定、两读取入口的调用者/scope/上下文/防重放、非法ID/前置授权、八项快照不重算；原订单查询及延迟初始化回归保持通过。Python语法、服务数据归属与Git差异检查通过，无新依赖。

VM验收：`63ead07`双服务镜像完成10组门禁及旧版健康回退/两个新操作缺失和当前恢复后完整复验。覆盖商户域隔离、未激活门禁先于非法ID、合法Long校验、TENANT/MANAGER/VERIFIER读取、两店隐藏、八字段逐值相等、撤销保留原金额/负向收入不归零/零值/超过int范围金额、缺失当前订单和用户券仍可读快照；原订单列表权限继续拒绝VERIFIER。角色变更、两种停用来源、门店停用/缺失和账号删除均保留原错误及当前Token注销；merchant停机明确503，恢复后成功，逐请求六类事实不变。

运行OpenAPI/UI/八项integer Schema、内部Bearer单独调用401、Gateway内部404、V4/V5、trade跨merchant库1142拒绝均通过；七类夹具清零，23组件就绪、只读根及Gateway唯一18080保持，其他七应用容器ID未变。导出后比对原merchant 52项、trade 26项操作全部不变，当前各53/27项operationId唯一，canonical与deployed导出一致。证据见`docs/verification/merchant-redemption-income.json`和两服务部署记录。

IDEA沿用merchant/trade现有开发配置，以本店TENANT/MANAGER/VERIFIER会话调用上述GET；Gateway完整路径为`/api/v1/merchant/redemptions/{id}/income-breakdown`。使用已有本店核销ID，临时验收账户已清理。finance权威接口已在[后续子项](REDEMPTION_FINANCIAL_CONTEXT.md)验收，trade尚未接线，列表/详情未实现；全量运行单体对比、进程强杀、断电、多实例竞争和TLS仍待后续阶段。
