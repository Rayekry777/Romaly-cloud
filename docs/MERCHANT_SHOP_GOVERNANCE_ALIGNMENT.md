# 管理端门店治理迁移对齐

状态：已实现

## 范围

- `GET /v1/admin/shops`
- `GET /v1/admin/shops/{shopId}`
- `POST /v1/admin/shops/{shopId}/suspension`
- `POST /v1/admin/shops/{shopId}/activation`

## 固定业务规则

- 仅具有`SHOP_GOVERN`权限的激活管理员可查询和变更门店，消费者与商户Token不能进入管理端登录域。
- 列表可按状态、城市、一级或二级分类和门店/租户关键词筛选；租户手机号仅返回脱敏值。
- 停用只允许`ACTIVE → SUSPENDED`，并在merchant本地事务中停用当时仍为`ACTIVE`的本店租户、店长和核销员。
- 恢复只允许`SUSPENDED → ACTIVE`，只恢复`disabled_source=SHOP_SUSPENSION`的账号；因员工治理或账号治理停用的账号保持停用。
- 状态命令必须带门店版本、1至500字规范化原因和8至128位幂等键；相同键和相同指纹返回原结果，相同键和不同请求返回冲突。
- 门店、账号联动与治理命令事实在merchant本地事务提交；会话失效、platform审计与实时刷新位于事务提交后，不进入本地数据库事务。
- 停用和恢复均追加platform审计，不修改历史审计；门店版本每次成功命令递增一次。

## 当前进度

微服务源码已完成四条原公开路径。查询仅访问merchant自有表；状态命令使用门店行锁、版本条件更新和账号选择性条件更新形成单库短事务，提交后注销受影响账号会话并以稳定派生键调用platform审计。精确重放不重复更新数据库，并再次执行提交后动作以修复短暂失败；审计接收方保证单事实。

merchant 92项测试通过。本地进程连接VM真实MySQL、Redis、identity与platform执行27项场景，结果与隔离单体逐项相等；实际OpenAPI四条路径、原operationId、Bearer、8至128位幂等头、DTO约束、错误响应、`/doc.html`及禁用Swagger UI均通过。没有新增依赖或Flyway。`e00d3e1`已按Git SHA定向部署VM，完整merchant回归和27项门店治理场景通过。跨版本回滚到`ae07246`时新路由从实际OpenAPI消失并返回404；恢复后路由受401保护，业务行数、V3、健康、只读根文件系统和仅Gateway 18080公开保持，随后完整套件及27项场景再次通过。本子项标记“已实现”。实时刷新仍属于阶段10未完成范围，当前没有把展示刷新事件误标为已实现。

### 2026-10-15 门店治理实时刷新生产（已实现）

停用或恢复首次提交时，同一merchant事务追加`MERCHANT_REVIEWED` Outbox，resourceId和shopId均使用门店字符串ID；原治理幂等键参与稳定事件ID，精确重放不生成第二条事件。RocketMQ发送在事务外执行，Broker失败不改变治理结果。VM已验证真实停用SSE、相同命令重放去重，以及消息服务中断期间恢复命令仍提交；恢复后原eventId完成Outbox确认、platform Inbox仅一条并到达管理SSE。本子项标记“已实现”，门店治理业务结果与公开契约未改变。
