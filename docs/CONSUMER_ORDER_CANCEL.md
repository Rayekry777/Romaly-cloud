# 消费者主动取消订单

2026-11-03状态：开发中。单体基线`VoucherTradeServiceImpl.cancelOrder`，公开`DELETE /v1/users/me/orders/{orderId}`，operationId `cancelMyVoucherOrder`，无公开幂等键或请求体，成功204空响应。

- 实时验证消费者后，短Seata事务以订单ID和用户ID锁定自有订单。缺失和他人订单同为404 `ORDER_NOT_FOUND`；仅PENDING_PAYMENT可取消，重复/支付/其他终态均409 `ORDER_STATUS_CONFLICT`。
- 不校验到期时间，已到期但尚未关闭的待支付订单仍可主动取消。状态条件更新与支付/超时关单争用同一订单行，只有赢家可返库或发券。
- productId为空时跳过库存，quantity为空返还1，保持历史兼容。商品明确不存在时保留500 `ORDER_STOCK_RESTORE_FAILED`；未知404、网络、鉴权或依赖故障503，不能降级为成功。
- trade只写订单状态/更新时间及关单Outbox；product独占库存和命令去重。沿用`order-expiry-restore:`加订单ID SHA256作为内部幂等键，取消和超时关单最终只允许一次返还。事件OrderClosed版本1，reason为USER_CANCELED；过期原reason PAYMENT_EXPIRED保持。
- 全局提交后才确认Outbox；确认故障由现有恢复任务按XID续办，不能把已提交取消伪装为失败。无消息发送、文件或第三方渠道进入全局事务。
- 无DDL、依赖升级、网关、内部命令范围或数据库授权变化，trade V5/product V2/finance V8保持。单体条件更新加本地事务已具备同等并发保护，本切片无需修改单体。

本地infrastructure 33项（7项环境跳过）、clients 45项、trade 154项聚合零失败，随后补充明确商品404错误码并完成15项专项复验；模块编译、Python语法和服务边界通过。数量null仅做单元兼容验证，实际V1列非空，不伪造空数量VM记录。VM将验证真实双库提交/故障回滚、Outbox末端失败后的product补偿、重复并发、支付/取消双向及XXL-JOB关单/取消双向裁决、实际OpenAPI、结构和账号边界、夹具清理与旧版回退恢复。无业务DDL或迁移；故障/竞态验收仅为指定夹具短暂创建触发器和锁，随后清理，并恢复原调度状态。验收前保持开发中；全量运行单体对比和运行韧性另列后续阶段。

首轮VM已通过基础状态、归属、空关联、过期未关闭、两依赖停机回滚、末端Outbox失败双库补偿和重复并发。竞态探针改用专属命名锁标记确认触发器持有订单行，避免依赖本环境不反映触发器等待的PROCESSLIST状态；首轮已自动清理夹具/触发器、恢复调度并回退已验证镜像，最终双向与跨版本验收仍待复验，不标记已实现。

时间夹具采用显式上海当前UTC+8业务时间，再通过真实详情的serverTime校验截止时间确实位于未来。MySQL当前会话为UTC，不能用会话NOW()+1小时假设上海业务未来时间；之前探针败方正确返回ORDER_PAYMENT_EXPIRED属于夹具错误，未放宽业务或竞态断言。所有失败探针均清理并回退，最终验收仍待完成。
