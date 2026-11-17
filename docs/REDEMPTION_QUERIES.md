# 商户与管理端核销列表及详情

2026-11-04状态：已实现。本批将finance只读权威上下文接入trade，完成以下四个公开GET的源码、本地测试及VM定向更新、故障恢复、旧版回退和当前恢复后完整复验。证据见[redemption-queries.json](verification/redemption-queries.json)；本批不代表阶段21全量业务零差异验收。

| 接口 | 微服务operationId | 权限与范围 |
|---|---|---|
| `GET /v1/merchant/redemptions` | `listMerchantRedemptions` | 当前经营身份及本店核销读取资格 |
| `GET /v1/merchant/redemptions/{id}` | `getMerchantRedemption` | 同上，缺失和跨店均为404 |
| `GET /v1/admin/redemptions` | `listAdminRedemptions` | 当前管理员具有`TRADE_READ`，全域只读 |
| `GET /v1/admin/redemptions/{id}` | `getAdminRedemption` | 同上，缺失为404 |

商户核销员沿用既有核销读取能力，不额外要求`ORDER_READ`。经营门禁必须先于Controller参数绑定和ID解析，保留停用、门店状态和注销当前Token等原约束；Service仍再次取得当前权威身份并限定门店。管理端复用现有管理员身份能力，并为本批两个核销GET增加`RedemptionAdminAccessInterceptor`：会话失效、账号状态、强制改密和身份依赖故障先于参数绑定；仅将`403 ADMIN_FORBIDDEN`延后到Service再次检查，使非法ID或分页先返回400，合法参数再返回角色权限403。identity现有内部接口已确认先校验当前账号、再检查改密、最后检查具体权限；本批代码、混合错误本地测试及VM实际请求验证均已完成，不再将此已知优先级差异留到阶段21。

## 详情和列表共用的31字段

响应保持`VoucherRedemptionVO`的31字段：`id`、`voucherId`、`orderId`、`productId`、`shopId`、`operatorId`、`status`、`statusLabel`、`useCount`、`remainingUseCount`、`voucherCode`、`productTitle`、`productCover`、`shopName`、`operatorName`、`redemptionMethod`、`merchantNote`、`income`、`canReverse`、`canAssistRefund`、`refundId`、`orderSource`、`dealChannel`、`promoterRole`、`promoterName`、`contentAddress`、`orderTime`、`paidTime`、`redeemedTime`、`reversedTime`、`reversalReason`。业务Long保持字符串，`useCount`读取真实历史值，不复用确认核销接口固定为1的写入响应。

名称、封面、操作人、核销方式、备注、核销和撤销时间、撤销原因均读取trade已有历史记录。`income`保持八项冻结快照：销售额、商户补贴、平台补贴、实付、服务费基数、费率、服务费、预计收入；金额空值按原口径为零，预计收入保留负数，不读取当前商品规则重算。

用户券缺失时`remainingUseCount`和`voucherCode`为null；存在用户券但剩余次数为null时按1展示。订单缺失时订单来源、成交渠道、推广角色和名称、内容地址及下单/支付时间均为null。核销记录的`orderId`为空时，可通过存在的用户券关联订单读取这些展示字段，但响应`orderId`仍保留null。历史关联缺失不把核销改判为404，也不修改历史快照。详情确认已授权且核销存在后才读取关联和finance；缺失、跨店记录不得触发后续资金读取。

## 最新退款展示与历史退款筛选

trade只读本库，finance通过`POST /internal/v1/redemptions/financial-contexts`返回权威最小上下文，不跨库SQL。独立`finance.redemption.read`身份只用于此读能力，不复用或扩大资金写权限。最新退款按退款ID倒序且只认逐券退款项；`latestRefunded`、`latestRefundActive`、`anyRefundSucceeded`和`settled`分别保留原含义，详见[核销资金权威上下文](REDEMPTION_FINANCIAL_CONTEXT.md)。

- `canReverse = 原核销状态SUCCEEDED && !latestRefunded && !latestRefundActive && !settled`。用户券不存在不额外禁止撤销展示。
- `canAssistRefund = !latestRefunded && !latestRefundActive && 用户券存在 && 用户券状态非REFUNDING/REFUNDED`。不额外依赖核销状态或是否结算。
- 最新退款成功时，展示状态为`REFUNDED`、标签为“核销已退款”，覆盖存储的`REVERSED`。否则依次保留“核销已撤销”“可撤销核销”“已核销”的原分支。`refundId`为最新退款ID，可以为空。
- 列表的成功退款判断使用`anyRefundSucceeded`，展示使用`latestRefunded`，不能互相代替。例如旧退款成功但新退款驳回时，退款列表仍可命中，详情展示按最新退款决定。

finance每批最多100条引用，允许同券多次核销但不允许核销ID重复。缺失、多余、重复、错配券ID、非法最新退款ID、缺少必要状态或依赖异常统一明确失败503 `FINANCE_AUTHORITY_UNAVAILABLE`，不得降级为未退款、未结算或成功。空候选不调用finance。每次请求内可缓存重复券/订单关联，不能把权威状态跨请求缓存为业务判断。

## 商户列表先筛选再分页

分页默认`page=1,size=20`，`page>=1`且`1<=size<=100`。时间使用ISO本地时间和`[from,to)`范围，`from>=to`返回400 `INVALID_REDEMPTION_RANGE`。状态trim后转大写，空白等同`ALL`；未知状态返回400 `INVALID_REDEMPTION_STATUS`。

| 筛选状态 | 候选与资金条件 |
|---|---|
| `ALL` | 本店全部核销 |
| `REDEEMED` | 存储状态`SUCCEEDED`且无任意历史成功退款 |
| `REVERSIBLE` | 存储状态`SUCCEEDED`、无任意历史成功退款且无结算明细 |
| `REVERSED` | 存储状态`REVERSED` |
| `REFUNDED` | 任意历史退款成功，不额外排除存储状态`REVERSED` |

`REVERSIBLE`筛选沿用单体规则，不额外排除最新活动退款；它与单条`canReverse`字段可能不同，不能为了名称一致改业务。结算只认精确事件`REDEMPTION-{id}`对应账本的结算明细存在性，不按批次状态放宽。

关键词最大120字符，trim后空白不筛选；匹配商品标题、操作人名称，正Long可精确匹配订单ID，12位数字可精确匹配券码摘要。SQL LIKE原有`%`和`_`通配行为保留，不新增转义语义。排序固定`redeemed_time DESC,id DESC`。

需要资金条件的三类状态必须遍历完整本店候选，每批100条读取finance并筛选，再累计最终total和截取请求页。候选按原批次末行的`redeemed_time,id`双键降序游标推进，即使整批被排除仍继续；避免批间新增排序首项导致OFFSET重复计数，或已读项撤销导致跳行。不为远程查询持有长事务或锁；各服务读取不是同一时刻的全局快照。不能先分页再过滤，也不能把本地未筛选COUNT作为总数。`ALL`/`REVERSED`及管理端无资金筛选时，可本地计数分页后读取当页资金用于31字段展示；管理端不新增商户筛选参数。

## 验证与交付边界

计划验证四GET的方法/路径和实际OpenAPI、31字段及八项金额Schema、默认分页和400/401/403/404/503、商户参数前授权与两店隔离、管理员`TRADE_READ`、历史和缺失关联、次卡实际次数、最新/历史退款差异、多批次先筛选后分页、资金故障恢复以及请求前后业务事实只读。无核销、券、二维码、账本或Outbox写入，不触发用户券惰性过期。

本批无DDL、Flyway、业务表、依赖或网关路由变化，仅trade接入既有独立只读凭据，不覆盖远端原环境文件。本地`mvn --no-transfer-progress -pl roamly-trade -am test`共302项（7项环境跳过）零失败；游标修正后两列表专项19项零失败并重新编译。Python语法、两项服务边界门禁回归、数据边界及差异空白检查通过。

VM运行`4de7da1`镜像，14组门禁通过：十组实际业务/契约/清理门禁、旧版四接口缺失、当前恢复后完整复验、23组件健康/只读根/Gateway唯一端口、其余八应用容器保持及受限日志。覆盖16种详情、31字段、三角色/两店、五状态、123候选且首100条全排除、标题/操作员/订单/券码/时间分页、当前改密和停用、finance/merchant/identity三依赖中断恢复、实际OpenAPI/UI、V5/V8及跨库1142。原27项操作和既有Schema完整不变，当前31项operationId唯一，全部夹具清零，安全nonce保留原生命周期。

首次VM尝试仅因验收管理员用户名超出既有VARCHAR(32)失败，脚本清理并自动回退后缩短夹具名称，未放宽业务/数据库约束。管理员非法输入与会话、改密、角色权限的混合优先级已通过本批VM；单体全量运行对照、进程强杀/断电、多实例竞争、TLS和跨服务读取一致性边界仍未验收，不以本批测试替代。
