# 商户头像迁移对齐

updatedAt: 2026-10-15
status: 已实现

## 单体业务基线

公开路径保持`PUT /v1/merchant/account/avatar`，请求只含十进制字符串`mediaId`，成功返回完整商户账号资料。单体在一个数据库事务内锁定商户账号和临时媒体，校验上传者、`MERCHANT_AVATAR`用途和有效期，绑定新头像、更新`merchant_account.avatar_media_id`与版本，并把仍归属该账号的旧头像标记删除；对象内容在事务提交后清理。

## 微服务处理设计

platform独占写入`business_media_asset`，merchant独占写入`merchant_account`，因此不模拟跨库SQL事务。处理拆为：

1. merchant持有账号级分布式锁，读取当前头像和账号版本；
2. 调用platform准备命令，绑定新头像但保留旧头像；
3. merchant在本地事务中条件更新账号引用，并写入可恢复的头像替换记录；
4. 本地提交后调用platform释放命令，校验新头像所有权后标记旧头像删除；
5. 对象删除失败保留platform清理标记，业务响应仍以已提交的头像引用为准。

准备和释放使用不同命令类型及幂等键，相同键不同载荷返回`BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT`。platform只接受`roamly-merchant`服务身份和`platform.media.merchant-avatar`范围，不接受用户Bearer或`TX_XID`。Gateway必须继续拒绝内部路径。

## 当前实现与验收

- 已实现`POST /internal/v1/business-media/merchant-avatar-bindings`。
- 已实现`POST /internal/v1/business-media/merchant-avatar-releases`。
- 已实现最小字符串ID DTO、OpenFeign签名、路径白名单、命令回执和路由级范围检查。
- 本地真实MySQL证明准备阶段不会删除旧头像，释放阶段只删除旧头像，重复命令返回首次结果，失败命令不留成功回执。
- 使用版本化`merchant-media-v2`身份新增头像范围；platform同时信任旧v1申请媒体身份，避免现有merchant镜像在切换期间中断。
- `876ce7a`已在VM完成18项签名内网检查：准备阶段新旧头像均保持绑定，释放阶段仅删除旧头像，真实S3对象删除后返回404且数据库重试标记清空，Gateway两种内部路径均为404。
- 已回滚到不含头像路径的`c51b3c8`并恢复当前镜像；回滚期间新路径安全缺失，恢复后18项检查再次通过，既有审计事实、命令回执和V2数据保持。
- merchant已注册原公开`PUT /v1/merchant/account/avatar`，保持字符串`mediaId`、Bearer权限、完整资料响应和原operationId。
- 账号级Redis令牌锁串行两段式命令；platform准备成功后，merchant在单个本地事务内条件更新`merchant_account.avatar_media_id/version`并追加`MerchantAvatarChanged` Outbox。
- platform释放成功后，merchant使用既有`command_deduplication`记录本地成功回执。进程若在本地提交后、保存释放回执前中断，相同请求只重试幂等释放；已有回执的重复请求继续返回单体的`BUSINESS_MEDIA_EXPIRED`。
- 隔离单体22项真实样例已固化，merchant 67项测试通过。`76b88e7`已按Git SHA定向部署，完整认证、账号、头像、定位、入驻、管理查询与审核回归通过。
- 实际OpenAPI保持`MerchantAccountController_updateAvatar`、Bearer与字符串ID Schema，并声明真实200/400/401/403/404/409/500/503响应；`/doc.html`可用且非目标Swagger UI保持关闭。
- 故障注入分别构造“platform准备已提交、merchant未提交”和“merchant引用与Outbox已提交、platform未释放”状态；相同公开请求均向前恢复。两个并发替换被账号锁串行，最终仅一个媒体为`BOUND`，其余旧媒体均为`DELETED`。platform停机期间新替换明确返回503，恢复后相同媒体成功绑定。
- 已回滚到`6c3cd21`确认公开头像路径从实际OpenAPI安全消失，再恢复`76b88e7`；业务行数、V3结构、健康与仅Gateway公开18080保持，恢复后故障恢复探针再次通过。

## 后续能力

- 当前恢复由相同公开请求触发；无人重试时的后台扫描收敛留到阶段20的统一任务调度，不影响本接口已返回结果的业务语义。
- `MerchantAvatarChanged`已持久化到merchant Outbox，但merchant通用RocketMQ发布器尚未实现，因此不宣称该事件已投递到Broker或投影。

本公开接口、跨服务媒体生命周期和两处中断窗口验收均已完成，商户头像子项标记“已实现”；阶段9仍因员工、门店治理和点评等范围保持“开发中”。
