# 商户员工迁移对齐

状态：已实现

## 范围

- `GET /v1/merchant/staff`
- `POST /v1/merchant/staff-invitations`
- `POST /v1/merchant/staff-invitations/{id}/revocation`
- `POST /v1/merchant/staff-invitations/acceptance`
- `POST /v1/merchant/staff/{id}/disablement`
- `POST /v1/merchant/staff/{id}/activation`

## 固定业务规则

- 只有绑定门店且状态为`ACTIVE`的`TENANT`可以查询、邀请、撤销和启停本店员工。
- 邀请目标必须是已注册、未创建入驻申请、未绑定门店的`VISITOR/NOT_APPLIED`账号；员工角色只允许`MANAGER`或`VERIFIER`。
- 邀请凭证为六位数字，数据库只保存“手机号 + 凭证”的HMAC-SHA256摘要，有效期60秒；签发响应仅在首次成功或有效幂等重放时返回明文凭证。
- 签发幂等键以租户账号为边界，相同键和相同请求返回原邀请及原凭证；相同键和不同请求返回冲突。
- 接受邀请在merchant本地事务内锁定账号和邀请，同时绑定`shop_id`、角色和`ACTIVE`状态；相同账号、凭证和接受幂等键允许重放。
- 错误接受尝试按账号在Redis中统计，60秒内达到5次返回429；Redis不可用时失败关闭。
- 员工列表不包含租户本人，只返回本店`MANAGER`和`VERIFIER`；跨门店邀请和员工统一按不存在处理。
- 停用员工写入`STAFF_MANAGEMENT`来源并撤销全部商户会话；启用后的账号恢复`ACTIVE`。

## 已确认的单体缺陷

隔离单体真实运行中，“启用员工”把停用字段设为`null`后使用普通实体更新，MyBatis默认忽略这些`null`字段，数据库因`chk_merchant_disabled_fields`拒绝`ACTIVE`状态与残留停用字段的组合，公开接口返回500。Controller契约、Service业务意图和数据库约束都要求恢复`ACTIVE`并清空停用字段；微服务实现将使用条件更新显式写入`NULL`。这是持久化处理修复，不改变员工可由租户重新启用的业务规则，VM对齐时单独记录该项差异。

## 当前进度

隔离单体已完成33项真实行为基线，覆盖权限、分页、邀请资格、签发幂等、有效凭证重放、接受失败限流、接受绑定、撤销、会话失效、启停和跨门店隔离。证据不保存手机号、Token或邀请凭证。

微服务实现已完成：邀请只在数据库保存HMAC摘要，明文只以60秒Redis缓存支持有效幂等重放；账号、申请资格和邀请使用行锁串行，接受动作在merchant本地事务内同时推进账号与邀请；员工启用以条件更新显式清空停用字段。83项merchant测试通过，连接VM真实MySQL/Redis执行时，除已记录的单体启用500外其余32项逐项一致，启用修复返回200并满足数据库约束。实际OpenAPI已验证六条路径、Bearer、幂等头、错误响应和DTO约束。

提交`ae07246`已按Git SHA定向部署VM，完整merchant回归和33项员工场景经Gateway/Nacos通过，只有Gateway公开18080。随后回滚到不含员工路由的`76b88e7`，确认新增路径缺失、数据与健康保持，再恢复`ae07246`并确认新增路径存在且受认证保护；未执行数据库降级或删除数据卷。本员工子项标记“已实现”，阶段9仍因门店治理与点评未完成而保持“开发中”。
