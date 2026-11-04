# 消费者券包查询对齐

2026-11-04状态：已实现。基线为单体`VoucherTradeServiceImpl.listVouchers/getVoucher/toVoucherVO`和`UserVoucherMapper.expireAvailableVouchers`。

- 公开路径保持`GET /v1/users/me/vouchers`和`GET /v1/users/me/vouchers/{userVoucherId}`；operationId分别为`listMyVouchers/getMyVoucher`，默认page=1/size=10，最大100。Long ID在HTTP序列化为字符串。
- 每次实时验证identity消费者；列表分页合法后、状态校验前执行本人的惰性过期。详情合法ID进入服务后、归属查询前执行过期。仅`UNUSED + expire_time IS NOT NULL + expire_time<=NOW()`推进为EXPIRED，使用原数据库时钟，不改其他状态、版本、use_time或剩余次数。
- 过期是独立本地提交，不把后续商品/门店HTTP放入事务；无效状态400、详情归属404、展示依赖503时仍保留已提交过期，identity拒绝和非法分页不刷新。空白状态不筛选，非空状态用Locale.ROOT大写且不trim，接受六种券状态。
- trade按本人归属和状态先COUNT再分页，保持原create_time DESC。同时间券顺序在单体未定义，本切片不新增排序语义。缺失及他人券统一404 USER_VOUCHER_NOT_FOUND。
- 券码、状态、时间来自trade；当前商品标题/使用规则和门店摘要来自现有product/merchant受限签名接口，允许下架/停用展示，只有明确业务404才为空。请求内缓存包含缺失结果；不输出剩余次数、HMAC、二维码密钥或资金字段。
- 不新增DDL、依赖、scope、投影、事件或网关配置。仅过期条件更新券状态，不创建二维码、核销、退款、账本或Outbox；product V2/merchant V4/trade V5保持。单体本轮未修改。

本地验证：`mvn --no-transfer-progress -pl roamly-trade -am test`通过infrastructure 33项（7项环境跳过）、clients 45项和trade 164项，共242项零失败，含新增9项券包服务/Controller测试。首次执行仅测试恢复mock时触发旧拒绝桩，改用doReturn后聚合回归通过，未改业务规则。Python语法与服务归属检查通过。无依赖变化，沿用已验证的BOM。

VM验收：`934b91c`仅trade镜像完成13组门禁及旧版健康回退/两个新GET缺失和当前恢复后完整复验。覆盖匿名/非法ID/分页零更新；仅本人到期UNUSED刷新及其他状态/其他用户保护；六状态、空白/不trim、默认页/筛选后COUNT/极大页；详情归属隐藏、券码和时间；当前下架商品/停用门店及缺失/删除关联；并发重复刷新和数据库NOW等值边界；product/merchant/identity依次停机503及恢复，确认展示失败保留已提交过期、身份失败零更新；运行OpenAPI/UI、唯一operationId、V2/V4/V5、内部路径404和跨库1142拒绝。

逐请求比较订单、券、核销、二维码、Outbox、商品和门店，只有预期过期券的status及自动update_time变化；八类夹具最终清零。23组件就绪，其他八应用容器ID保持，只读根及Gateway唯一18080保持。运行OpenAPI导出到`docs/openapi/trade*.json`，当前trade共25项operationId唯一；补充实际端点只读检查通过page/size默认值和上下限、字符串ID、date-time和11字段Schema。证据见`docs/verification/consumer-vouchers.json`和`trade-deployment.json`。

IDEA沿用trade现有开发配置和VM可达中间件，运行后以消费者Bearer访问上述两个GET；列表默认page=1/size=10，详情使用自己的用户券ID。此查询会刷新本人到期未使用券，请使用测试账户。全量运行单体对比仍属阶段21；进程强杀、断电、多实例竞争和TLS未验收。
