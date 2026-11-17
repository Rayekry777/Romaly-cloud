# 消费者订单详情对齐

2026-11-03状态：已实现。基线为单体`VoucherTradeServiceImpl.getOrder/toOrderVO/toVoucherVO/toProductVO`，公开路径`GET /v1/users/me/orders/{orderId}`，operationId `getMyVoucherOrder`。

- trade先同步校验identity消费者会话，再以`id+user_id`读取订单，不存在和他人订单统一404 `ORDER_NOT_FOUND`，在归属确认前不查券或其他所有者。
- 订单金额、标题、补贴、来源和带货人为历史快照。product现有签名订单摘要追加当前封面、有效期、使用规则与券型中文名；门店复用merchant摘要。下架/未审核商品及停用门店仍可展示；明确业务404才为空，调用失败503。
- 用户券按原`sequence_no ASC`排序，券码、状态、有效期、使用时间只读trade事实；标题和使用规则使用券自身product_id的当前商品，门店使用券自身shop_id。请求内缓存包含缺失结果，避免同订单多券重复调用。
- `paymentStatus`严格保留“有券为SUCCEEDED，无券为null”的基线；不以当前订单状态或finance支付表推断。详情不会自动过期用户券，也不签发二维码、写Outbox、核销或账本。
- 消费者商品使用紧凑VO构造器，额外明细/套餐/标签数组保持空，其余扩展字段为null。管理端继续忽略新增内部展示字段，其公开封面/规则空值保持不变。
- 无DDL、依赖升级、网关调整或跨库SQL，product V2/merchant V4/trade V5保持。旧product镜像不返回新增字段，故发布先product再trade、回退先trade再product。
- 单体消费者`shop.images`逗号越界同步修正为保留空首项，与已修正的merchant摘要相同；不清洗历史字段。

本地验证：infrastructure 33项（7项环境跳过）、clients 45项、product 118项及trade 146项最终零失败，包含消费者归属/券展示/失效时间和Controller错误码。单体定向首图1项回归通过，提交`6b91e1b`；Python语法和服务边界检查通过。

`0879d85`双服务镜像通过11组VM验收与旧版回退/当前恢复后完整复验，覆盖双消费者归属、五种券状态/序号/券码/时间、各券自身关联、历史与当前展示分离、缺失关联、下架停用展示、三依赖故障恢复、实际OpenAPI/Knife4j、V2/V4/V5、跨库拒绝和夹具清理。逐请求比对商品、门店、订单、券、二维码和所属Outbox零变化；七类夹具均清零，其余七应用容器ID保持，23组件就绪、只读根及Gateway唯一18080均通过。证据见`docs/verification/consumer-order-detail.json`。全量运行单体对比留待阶段21，强杀、断电、多实例与TLS仍未验收。

最终只读文档补验通过：`/doc.html`与`/v3/api-docs`为200，`/swagger-ui.html`和`/swagger-ui/index.html`为404；product 24项和trade 22项operationId唯一，所有Schema引用完整。探针读取完整响应体后再关闭连接，避免仅检查状态就断开造成Windows隧道线程告警；四端点实际读取复验通过，该工具调整不改变已部署服务。
