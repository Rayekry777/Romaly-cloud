# Merchant公开入驻对齐

updatedAt: 2026-10-15
status: 公开入驻、管理端列表/详情、私有媒体读取及批准/驳回均已完成VM与回滚恢复验收

## 公开接口

- `GET /v1/merchant/application`
- `PUT /v1/merchant/application`
- `POST /v1/merchant/application/submission`

管理端只读接口已完成实现与VM验收：

- `GET /v1/admin/merchant-applications`
- `GET /v1/admin/merchant-applications/{applicationId}`
- `GET /v1/admin/merchant-applications/{applicationId}/media/{mediaId}/content`

管理端审核命令已实现并完成VM验收：

- `POST /v1/admin/merchant-applications/{applicationId}/approval`
- `POST /v1/admin/merchant-applications/{applicationId}/rejection`

公开路径、响应信封、字符串业务ID、Bearer登录域、提交`Idempotency-Key`格式、错误码和OpenAPI operationId保持单体定义。23项无敏感信息场景覆盖空申请、完整草稿、权威媒体摘要、乐观锁冲突、必填幂等头、提交、相同键重放、不同键冲突、待审核不可编辑、绑定媒体不可删除、账号状态与跨账号隔离。

## 服务与数据边界

merchant独占写入`merchant_application`和`merchant_account`，只读取自有城市、区县与门店分类。platform独占写入`business_media_asset`；merchant只发送账号ID、申请ID、营业执照ID和有序经营图ID，并接收不含桶、对象键或存储凭据的最小摘要。没有跨库SQL、共享Mapper、共享Entity或客户端自行判断媒体状态。

草稿保存先在merchant事务中完成字段、营业时间、城市区县、二级类目和乐观锁判断，再调用platform幂等续租；只有续租成功才允许merchant事务提交。提交锁定账号与申请，校验完整资料，使用外部幂等键派生固定内部绑定键；platform绑定成功后，merchant在同一本地事务中把申请和账号推进为`PENDING`。任一远程错误都失败关闭，不能降级为成功。

内部请求签名绑定方法、精确路径、请求ID、追踪上下文、内部幂等键和实际正文。OpenFeign不自动重试，不传播用户Bearer或`TX_XID`。platform已审查的媒体错误映射为稳定公开错误，连接失败、超时或未知下游响应统一返回`PLATFORM_MEDIA_SERVICE_UNAVAILABLE`。

批准命令先读取申请并在事务外向platform确认已绑定媒体快照；绑定媒体在申请提交后不可换绑，待审核申请也不可编辑。随后merchant本地短事务按申请ID加锁，按原顺序处理终态重放、状态、版本、完整资料和区县，创建唯一`source_application_id`门店并条件更新申请和游客账号。驳回在同类短事务中保存去空白原因并条件更新账号。远程媒体、Redis会话失效、identity摘要和platform审计都不进入数据库事务。

本地事务提交后，每次原命令和精确重放都会重新执行商户会话失效，并用“申请+决定+外部幂等键”派生稳定platform审计键和稳定追踪ID。platform审计或identity摘要不可用时接口明确失败；merchant决定不会回滚，客户端用原幂等键重试会读取原决定、补齐同一审计事实后返回原结果。同键异版本/原因继续返回审核幂等冲突，不会重复建店或改变决定。

## 已验证

- 隔离单体真实MySQL/Redis执行23项入驻场景，证据不保存Token、手机号、媒体ID或时间戳。
- 本地merchant连接VM独立MySQL、Redis、真实platform和Gateway媒体接口，执行相同23项场景并逐项相等。
- merchant 39项测试零失败；clients 6项签名HTTP测试零失败；模块编译、打包与服务边界检查通过。
- 实际OpenAPI包含三条路径、原operationId、Bearer安全声明、单体响应集合和提交必填幂等头；`/doc.html`可用，旧Swagger入口为404。
- 没有新增Flyway，继续使用V1中的账号与申请状态约束和唯一索引。
- 提交`5d748f3`按Git SHA构建并定向部署VM；真实Gateway执行23项场景，认证、账号安全和地域链路回归通过。
- VM有11个正式运行容器且全部健康，仅Gateway公开18080；merchant使用只读根文件系统，三个服务身份文件均为0600，最近受限日志无`ERROR`/`FATAL`或凭据标记。
- 已从`5d748f3`回滚到上一个已验证merchant版本`1b8be14`，确认健康和Gateway基础接口后恢复；恢复后23项入驻场景再次全部通过。
- 管理端列表与详情完成44项merchant、8项clients测试；本地和VM Gateway均执行10项隔离单体管理端基线，identity权限、platform媒体快照和敏感查看审计全部通过。
- 实际OpenAPI已增加两条管理端只读路径，保留单体operationId、Bearer声明、参数校验和错误响应。
- 提交`b131b2b`按Git SHA定向部署；回滚`5d748f3`确认旧版本健康且新路由不存在，再恢复`b131b2b`。业务行数、仅Gateway 18080公开和容器健康保持，恢复后完整认证、账号、地域、公开入驻和管理端查询再次通过。
- 管理端基线已从10项扩展为17项，新增私有媒体权限、ID、申请与媒体归属及成功字节响应头；真实单体与本地微服务逐项相等。
- 当前merchant 47项、clients 8项测试通过，本地真实SeaweedFS成功读取的字节长度与platform元数据一致；实际OpenAPI包含第三条管理端只读路径、原operationId、Bearer和`image/*`。
- `d35763d`已部署VM；17项管理端场景经Gateway全部通过。回滚`b131b2b`确认旧OpenAPI无私有媒体路径后恢复，merchant行数、迁移、健康和端口隔离保持，恢复后23项公开入驻与17项管理端场景再次通过。
- 管理端批准/驳回已固化17项隔离单体基线，并在本地merchant连接VM MySQL、Redis、identity、platform和SeaweedFS时逐项相等；覆盖权限、请求校验、版本冲突、建店与账号原子更新、根类目映射、会话失效、精确重放、同键冲突、相反决定及两条platform审计事实。
- merchant当前55项测试零失败，实际本地和VM OpenAPI均包含两条POST、原operationId、Bearer、必填幂等头与请求Schema；无新依赖或Flyway。18项审核场景覆盖驳回后重登恢复草稿与审核字段清理。`6c3cd21`部署后经Gateway全部通过；回滚`d35763d`确认旧版无审核路由且既有私有媒体路由保留，恢复后完整套件再次通过。

## 尚未完成

- platform绑定提交后、merchant事务提交前若进程崩溃，公开请求重试可凭相同绑定与提交幂等语义向前恢复，但尚无自动扫描、补偿命令或Seata全局结果收敛。
- 批准/驳回子项已完成；公开入驻的platform绑定成功后、merchant本地提交前崩溃仍仅支持相同命令向前重试，尚无自动扫描或全局结果收敛。

证据：`docs/baseline/merchant-application-samples.json`、`docs/baseline/merchant-application-admin-query-samples.json`、`docs/baseline/merchant-application-review-samples.json`、`docs/verification/merchant-application-local.json`、`docs/verification/merchant-admin-application-query-local.json`、`docs/verification/merchant-application-review-local.json`、`docs/verification/merchant-application.json`、`docs/verification/merchant-admin-application-query.json`、`docs/verification/merchant-application-review.json`、`docs/verification/merchant-rollback.json`、`docs/openapi/merchant.json`和`docs/openapi/merchant-deployed.json`。

### 2026-10-15 审核实时刷新生产（已实现）

批准或驳回首次提交时，同一本地事务追加`MERCHANT_REVIEWED` Outbox；批准携带新门店字符串ID，驳回保持shopId为null，resourceId均为申请ID。精确重放继续补齐会话失效和审计，但不重复写业务行或实时事件。VM已用真实驳回命令验证SSE字段、空shopId契约、Outbox确认和精确重放不重复；同一轮故障恢复还验证platform Inbox去重与恢复消息送达。本子项标记“已实现”，审核业务规则、公开接口和数据库结构均未改变。

### 2026-10-27 入驻申请同步导出（已实现）

单体通配导出中的`merchant-applications`、`merchant_applications`和`applications`归merchant本地实现。Gateway以三条POST字面路径精确覆盖，未迁移资源继续进入platform通配入口。Service先校验资源白名单，再复用同请求已有权威管理员结果或向identity要求`MERCHANT_APPLICATION_REVIEW`，并再次核对权限；只读取merchant自有`merchant_application`七个字段，不访问identity或platform数据库。

查询按ID稳定读取10001行判断10000行上限；XLSX保持单体列顺序、中文标题、字符串ID、别名文件名和二进制媒体类型，并执行XML转义和公式前缀保护。完整回归通过infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和merchant 156项，零失败；无新增Flyway、依赖、跨库SQL或共享Entity。提交`1845289`完成10组VM检查：三别名权威XLSX、权限、公式防护、未迁移订单的platform归属、identity故障恢复、真实10001行超限、实际OpenAPI、V4、跨库拒绝、夹具清零、双服务回滚恢复和容器隔离均通过。证据见`docs/verification/merchant-application-export.json`，本子项标记“已实现”；进程强杀、断电与TLS不在本次范围。
