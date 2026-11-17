# 核销资金权威上下文

2026-11-04状态：已实现。本子项提供finance内部只读能力与Feign契约；trade业务接线、公开核销列表/详情仍未实现。

- `POST /internal/v1/redemptions/financial-contexts`，operationId为`queryRedemptionFinancialContexts`。正文items为1至100对正Long字符串redemptionId/voucherId，同核销ID不得重复，同券多次核销允许；16KiB正文上限，不接收查询串、Bearer、XID或幂等键。调用方先验证公开用户权限及trade资源归属，finance不跨库反查ID绑定。
- 单条finance SQL以参数JSON_TABLE展开引用，按输入顺序完整返回。最新退款以refund.id倒序，关联只认voucher_refund_item；voucher_refund.voucher_id是兼容字段，不用于这次判断。不存在的退款或结算事实返回对应false和空latestRefundId，不生成业务记录。
- latestRefunded仅最新退款满足status=SUCCEEDED或execution_status=SUCCESS/SUCCEEDED；latestRefundActive仅最新退款满足status=REQUESTED/PROCESSING或execution_status=NOT_STARTED/WAITING_EXECUTION/PROCESSING。此为单体toVO的展示口径，不能替代资金命令更严格的退款阻断检查。
- anyRefundSucceeded使用任意历史退款的相同成功判定，供原列表筛选；即使最新退款驳回，该值仍可能为true。settled仅判断settlement_item连接fund_ledger_entry后是否存在精确事件REDEMPTION-{id}，不按批次状态或当前账本余额过滤。以上口径分别保持单体实现，不用一个泛化布尔覆盖。
- 响应仅含原引用、最新退款ID和四个布尔值，不返回金额、原因、渠道、用户信息或Entity。必填布尔使用不可空模型构造器，响应缺字段时Feign解码失败，不默认为false。查询失败不返回“未退款/未结算”成功结果；命令仍在执行时重新读取权威事实。
- 独立finance.redemption.read身份只允许roamly-trade，使用Ed25519正文签名、请求ID/追踪上下文和finance既有技术nonce去重。支付/核销写身份不能调用，读身份不能记账/撤销/支付；不修改原写scope或支持上下文接口。未配置只读信任时拒绝全部请求。
- finance配置仅新增ray.internal.redemption-read-trusted-keys / RAY_INTERNAL_REDEMPTION_READ_TRUSTED_KEYS。部署在新目录`/home/ub001/roamly-cloud/finance-redemption-read`原子创建finance.env公钥信任与trade.env独立私钥，目录700/文件600，已有文件只验证不覆盖，原core/.env与其他环境文件不改写。finance仅加载公钥文件，trade私钥留待下一阶段接线；仓库只保存脱敏模板。
- Feign契约使用ray.internal.finance-redemption-read.caller/key-id/private-key，禁自动重试与凭据日志；本轮仅独立运行时测试，尚未注册到trade应用，不要求更新现有trade容器配置。无新依赖、DDL、Flyway、表、索引或数据库授权，finance保持V8。

本地验证：`mvn -pl roamly-finance -am test`通过infrastructure 33项（7项环境跳过）、clients 49项和finance 125项，共207项零失败；补充不可空响应模型后，定向8项（clients 3、finance 5）零失败，相关模块编译通过。覆盖真实Feign签名/解码、写路径与外部上下文拒绝、响应缺状态失败、独立scope/调用方/重放/nonce存储故障、引用边界与防御复制。finance沿用已有SLF4J LoggerFactory，不为日志单独增加Lombok依赖。

VM验收：`3ee2e15`仅finance镜像完成10组门禁及旧版健康回退/接口缺失和当前恢复后完整复验。覆盖最新退款按ID而非创建时间、SUCCESS/SUCCEEDED兼容成功、五种展示活动条件及RETRY_WAITING/MANUAL_REQUIRED/PARTIAL_SUCCESS不额外放宽、旧成功后新驳回保留any=true/latest=false、兼容voucher_id列不替代逐券关联；结算PROCESSING/FAILED/SUCCEEDED三类批次只要有明细均为settled，只有账本没有明细则为false。共享用户券的多核销、缺失默认、Long最大值与超过2^53精度、100项边界、非法/重复/超限/超大正文均符合契约。

真实旧写凭据不能读取，新读凭据不能确认核销/撤销/创建支付；Bearer/XID/幂等键、查询串、方法、正文篡改、未来时间及错误调用者均拒绝。重复nonce与并发同nonce分别拒绝重放和产生一200一401。运行OpenAPI/UI、所有引用与1至100数组Schema、最小七字段、Gateway内部404、V8及finance跨trade库1142通过。每次HTTP前后比较业务事实不变，七类退款/明细/尝试/账本/批次/结算明细/Outbox夹具清零，安全nonce保留正常过期生命周期。

23组件就绪、finance只读根及Gateway唯一18080保持，其他八应用容器ID不变。finance原29项操作逐项不变，当前30项operationId唯一；运行文档已导出到finance.json和finance-deployed.json且一致。身份目录700/文件600、公私钥配对和scope已验证；finance只加载公钥文件，私钥未写入镜像、日志或仓库。证据见`docs/verification/redemption-financial-context.json`及`finance-deployment.json`。

IDEA开发环境按脱敏模板注入finance公钥信任；内部请求需正文签名，普通Bearer不能调用。trade下一阶段再注册FinanceRedemptionReadClient并加载已准备的独立私钥文件，不能直接开放此内部路由给前端。本轮未执行finance数据库停机或进程强杀；nonce存储故障503由本地测试覆盖。全量运行单体对比、断电、多实例应用竞争和TLS仍待阶段21/22。
