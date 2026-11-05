# 商户、管理端退款写接口

日期：2026-11-05。状态：开发中；源码与本地聚焦验证已完成，真实MySQL/Seata、Gateway与虚拟机验收由主线继续执行。本专题不将阶段21全量对齐标记为完成。

## 公开契约

| 方法与路径 | operationId | 授权 |
|---|---|---|
| `POST /v1/merchant/after-sales` | `createMerchantAfterSale` | 当前经营账号、活动门店、AFTER_SALES_CREATE |
| `POST /v1/admin/refunds` | `createAdminRefund` | 当前管理员、完成强制改密、REFUND_MANAGE |
| `POST /v1/admin/refunds/{id}/retry` | `retryAdminRefund` | 同上 |

请求头继续使用8至128字符的`Idempotency-Key`。商户订单和券ID保持字符串，管理员保持原Long DTO；管理员券集合不新增元素正数或非空Bean校验。会话和经营门禁先于MVC绑定，具体权限在绑定完成后再次检查。原声明允许说明500字，但两仓数据库列均为`varchar(100)`；已将单体与微服务AdminRefundDTO、MerchantRefundDTO同时收紧到100，避免101至500字输入在落库时截断。未扩大到消费者退款说明等其他契约。

## 数据归属与处理

finance只写自身退款主表、逐券快照、原执行尝试、命令去重及Outbox。trade独占订单和券状态，使用独立`trade.refund.managed.write`服务身份接收`/internal/v1/refunds/managed-reservations`。独立配置为`ray.internal.trade-managed-refund.*`、`ray.trade.managed-refund-url`，默认未配置密钥不能成功执行内部调用；不把消费者Bearer转为服务凭据。

finance在同一个短Seata事务内取得订单协调锁，并以两次单表`FOR UPDATE`当前读读取REQUESTED、PROCESSING、SUCCEEDED退款及其逐券集合；不使用跨库SQL或Seata不支持的JOIN锁。只向trade传递本次选择券交集、排序后的activeVoucherIds。trade锁订单和券后按原顺序判断订单PAID、券归属与状态、活动退款、当前商品存在和当前退款政策。非法管理员券ID在订单PAID判断后统一为409，不能被内部参数绑定提前改为400。

去重指纹包含source、申请人、订单、排序去重券集合、原因及说明；null说明与空字符串保持不同。实际首券及逐券返回保持第一次输入的distinct次序。主退款金额按订单payAmount、quantity和sequenceNo分摊；逐券refundableAmount优先券customerPaidAmount，两者允许不同，不套用消费者路径的合计相等约束。redeemed、收入与手续费来自最新成功核销，USED与存在核销历史相互独立。

MERCHANT选择任何USED券即PENDING_REVIEW，不创建渠道尝试、不发布执行唤醒；全UNUSED为AUTO_APPROVED并创建一次执行任务。ADMIN无论初始判断如何，均在同一个全局事务中同步调用人工批准状态机，最终MANUAL_APPROVED，避免重复排队。公开返回使用当前订单商品标题及finance最近支付渠道；缺失关联保持null，依赖异常返回明确503。

## 失败重试修复

FAILED人工重试复用原attempt的ID和首次渠道幂等键，不按新HTTP重试键生成第二笔渠道退款。有效旧租约或多个历史尝试等歧义状态返回409，不擅自抢占执行。原尝试恢复WAITING，失败逐券恢复PENDING，trade订单由REFUND_FAILED恢复REFUNDING；不修改金额快照或已记账分录。重复重试看到PROCESSING后返回原事实。

仅Mock测试场景在人工重试时刷新为当前服务配置，保持单体原“新尝试读取当前Mock配置”的结果；原渠道幂等键、支付和退款金额保持不变。已覆盖先前ALWAYS_FAIL、当前SUCCESS的人工重试及成功渠道结果。

每次Worker执行生成唯一lease token，同时用于领取和结果提交，防止同节点旧调用在租约重领后冒充新持有者。渠道键保持稳定，trade结果命令另以退款聚合版本和结果区分，避免人工重试前MANUAL_REQUIRED与之后SUCCEEDED争用同一命令幂等键。单体同步采用原attempt复用、有效租约门禁、唯一lease token及审批/重试恢复订单REFUNDING的最小修复。

## 验证与限制

本地聚焦测试包含：三入口MVC及说明100/101边界、先认证再坏JSON/非法ID、待审核不入队、自动及管理端分流、输入顺序、双金额口径、null/空说明指纹、跨来源重放冲突、无效权威回执503、原attempt复用、有效旧租约拒绝、唯一租约token、旧结果拒绝及成功/失败资金结果。随机端口测试读取实际`/v3/api-docs`和`/doc.html`。

已执行的验证命令：

- 微服务：`mvn -pl roamly-finance -am '-Dtest=ManagedRefund*,AdminRefundDecisionTransactionTest,FinanceRefundExecutionWorkerTest,FinanceRefundExecutionResultTransactionTest,FinanceRuntimeContractTest,FinanceAdminAuthorityServiceTest,MerchantAfterSalesBusinessFilter*' '-Dsurefire.failIfNoSpecifiedTests=false' test`，41项通过，包含随机端口OpenAPI及页面。
- 单体：`mvn -pl ray-server -am '-Dtest=ManagedRefundDescriptionValidationTest,VoucherRefundServiceImplTest,RefundExecutionWorkerTest,RefundExecutionResultServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`，20项通过，相关模块完成编译。
- 最后针对重放先序、当前读防旧快照及Mock场景刷新复跑：`mvn -pl roamly-finance -am '-Dtest=AdminRefundDecisionTransactionTest,ManagedRefundTransactionTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`，13项通过，和上述41项属于重叠验证，不累加为独立测试数。单体20项亦在Mock场景刷新后复跑通过。
- 两仓任务文件`git diff --check`通过；既有文件换行规范提示不影响结果。说明收紧和重试修复未生成DDL变化。

尚需主线完成真实库事务和并发验证、跨服务成功/回滚、MQ唤醒与扫描恢复、数据库账号跨库1142、独立scope与签名拒绝、旧镜像回滚和当前恢复。源码或mock通过不代表上述运行验收已完成；本批无Flyway结构变化，不执行repair或修改历史迁移。
