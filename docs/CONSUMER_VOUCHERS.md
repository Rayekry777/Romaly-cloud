# 消费者券包查询对齐

2026-11-04状态：开发中。基线为单体`VoucherTradeServiceImpl.listVouchers/getVoucher/toVoucherVO`和`UserVoucherMapper.expireAvailableVouchers`。

- 公开路径保持`GET /v1/users/me/vouchers`和`GET /v1/users/me/vouchers/{userVoucherId}`；operationId分别为`listMyVouchers/getMyVoucher`，默认page=1/size=10，最大100。Long ID在HTTP序列化为字符串。
- 每次实时验证identity消费者；列表分页合法后、状态校验前执行本人的惰性过期。详情合法ID进入服务后、归属查询前执行过期。仅`UNUSED + expire_time IS NOT NULL + expire_time<=NOW()`推进为EXPIRED，使用原数据库时钟，不改其他状态、版本、use_time或剩余次数。
- 过期是独立本地提交，不把后续商品/门店HTTP放入事务；无效状态400、详情归属404、展示依赖503时仍保留已提交过期，identity拒绝和非法分页不刷新。空白状态不筛选，非空状态用Locale.ROOT大写且不trim，接受六种券状态。
- trade按本人归属和状态先COUNT再分页，保持原create_time DESC。同时间券顺序在单体未定义，本切片不新增排序语义。缺失及他人券统一404 USER_VOUCHER_NOT_FOUND。
- 券码、状态、时间来自trade；当前商品标题/使用规则和门店摘要来自现有product/merchant受限签名接口，允许下架/停用展示，只有明确业务404才为空。请求内缓存包含缺失结果；不输出剩余次数、HMAC、二维码密钥或资金字段。
- 不新增DDL、依赖、scope、投影、事件或网关配置。仅过期条件更新券状态，不创建二维码、核销、退款、账本或Outbox；product V2/merchant V4/trade V5保持。单体本轮未修改。

本地验证：`mvn --no-transfer-progress -pl roamly-trade -am test`通过infrastructure 33项（7项环境跳过）、clients 45项和trade 164项，共242项零失败，含新增9项券包服务/Controller测试。首次执行仅测试恢复mock时触发旧拒绝桩，改用doReturn后聚合回归通过，未改业务规则。Python语法与服务归属检查通过。无依赖变化，沿用已验证的BOM。

待VM验收：实际OpenAPI/UI、真实Gateway过期及分页/隔离/故障、旧镜像回退与恢复后复验、数据边界和夹具清理。列表与详情运行OpenAPI均将在部署后导出。全量运行单体对比仍属阶段21。
