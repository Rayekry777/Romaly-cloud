# 商户头像迁移对齐

updatedAt: 2026-10-15
status: platform前置能力已实现；merchant公开接口开发中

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
- 隔离单体22项真实样例已固化，新增merchant单元与Controller测试后模块共67项；本地源码阶段不声明VM或崩溃窗口验收完成。

## 未完成

- merchant新镜像部署、实际OpenAPI、Gateway端到端和数据库回执核对。
- 准备后、本地提交后两个进程中断窗口的故障注入与相同请求恢复验证。
- 单体与微服务的400/401/403/404/409、并发替换和实际图片读取全量对比。

完成这些项目之前，公开头像接口保持“开发中”，阶段9头像能力不能标记已实现。
