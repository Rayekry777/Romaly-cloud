# 消费者主动取消订单

2026-11-03状态：已实现。单体基线`VoucherTradeServiceImpl.cancelOrder`，公开`DELETE /v1/users/me/orders/{orderId}`，operationId `cancelMyVoucherOrder`，无公开幂等键或请求体，成功204空响应。

- 实时验证消费者后，短Seata事务以订单ID和用户ID锁定自有订单。缺失和他人订单同为404 `ORDER_NOT_FOUND`；仅PENDING_PAYMENT可取消，重复/支付/其他终态均409 `ORDER_STATUS_CONFLICT`。
- 不校验到期时间，已到期但尚未关闭的待支付订单仍可主动取消。状态条件更新与支付/超时关单争用同一订单行，只有赢家可返库或发券。
- productId为空时跳过库存，quantity为空返还1，保持历史兼容。商品明确不存在时保留500 `ORDER_STOCK_RESTORE_FAILED`；未知404、网络、鉴权或依赖故障503，不能降级为成功。
- trade只写订单状态/更新时间及关单Outbox；product独占库存和命令去重。沿用`order-expiry-restore:`加订单ID SHA256作为内部幂等键，取消和超时关单最终只允许一次返还。事件OrderClosed版本1，reason为USER_CANCELED；过期原reason PAYMENT_EXPIRED保持。
- 全局提交后才确认Outbox；确认故障由现有恢复任务按XID续办，不能把已提交取消伪装为失败。无消息发送、文件或第三方渠道进入全局事务。
- 无业务结构迁移、依赖升级、网关、内部命令范围或数据库授权变化，trade V5/product V2/finance V8保持。单体条件更新加本地事务已具备同等并发保护，本切片未修改单体。

本地infrastructure 33项（7项环境跳过）、clients 45项、trade 154项聚合零失败，随后补充明确商品404错误码并完成15项专项复验；模块编译、Python语法和服务边界通过。数量null仅做单元兼容验证，实际V1列非空，不伪造空数量VM记录。

`33270f2`仅trade镜像通过14组VM门禁和旧版回退/当前恢复后完整复验：基础状态/归属/空关联/到期未关闭、身份与product停机回滚及恢复、末端Outbox失败后的product库存与防重回执补偿、重复并发、支付/取消双方先行和真实XXL-JOB关单/取消双方先行均通过。仅合法赢家产生库存返还或支付/券/账本事实。实际OpenAPI、Knife4j与非目标UI、204空Schema、V5/V2/V8、跨库1142拒绝均通过。十类夹具清零，定向临时触发器/锁清理且原调度恢复，其余八应用容器ID保持，23组件就绪、只读根和Gateway唯一18080检查通过。证据见`docs/verification/consumer-order-cancel.json`。

验收以专属命名锁标记确认触发器已经持有订单行，避免依赖本环境不反映触发器等待的PROCESSLIST状态。时间夹具显式采用上海当前UTC+8业务时间，并通过真实serverTime校验未来截止时间；MySQL UTC会话的NOW()不作为业务时间真源。安全nonce沿用既有生命周期，不删除其他请求生成的防重放记录。全量运行单体对比、进程强杀、断电、多实例争用和TLS仍未验收。
