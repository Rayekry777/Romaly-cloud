# 消费者公开主页与内部城市偏好

2026-11-05状态：开发中。本批新增两个公开接口及content/merchant两个独立内部只读能力，头像不在本批范围；源码与本地验证完成，未部署VM，不标已实现。无依赖、Flyway或业务表变更。

公开入口保留单体路径和运行时标识：`GET /v1/users/{userId}/profile` / `UserController_profile`，`PUT /v1/users/me/city-preference` / `UserController_updateCityPreference`。原注解标识分别为getUserProfile/updateCurrentUserCityPreference；以identity现有Controller_method运行时规则为准。

公开主页匿名可读，携带无效Bearer不额外鉴权；用户不存在先返回404 USER_NOT_FOUND，不调用content。响应仅id/nickName/icon/gender/followee/fans/postCount七字段，资料缺失或未知性别使用UNDISCLOSED，不暴露手机号、生日或内部城市。content仅统计原follow关系两方向和status=0动态，不按城市/分区/账号额外过滤。失败、缺字段、错误用户ID或无效计数503 CONTENT_PROFILE_SERVICE_UNAVAILABLE，不能返回伪造零值。

城市偏好沿用HTTP消费者拦截器，门禁先于正文验证；cityCode为1至16位[A-Za-z0-9_-]，不trim、不收窄为六位数字。先调用merchant权威验证启用城市，再更新identity已有user_profile；CITY_NOT_FOUND保持404，资料缺失USER_PROFILE_NOT_FOUND保持404且不创建，其他依赖失败503 MERCHANT_CITY_SERVICE_UNAVAILABLE。仅更新current_city_code，成功204无响应体，不影响性别、生日和昵称。城市验证位于本地短事务前，后续本地写不持有跨HTTP锁。

内部契约：

| 所有者 | 方法/路径 | 独立scope | 响应 |
|---|---|---|---|
| content | GET /internal/v1/users/{userId}/profile-counts | content.user-profile.read | UserProfileCounts(userId,followee,fans,postCount) |
| merchant | GET /internal/v1/cities/{cityCode}/profile-availability | merchant.city.profile-read | EnabledCitySnapshot(code) |

两个只读能力仅接受roamly-identity独立公钥与scope；无配置时拒绝本能力全部请求。GET不得携带查询串、正文、Authorization、TX_XID或Idempotency-Key；Ed25519签名绑定目标服务/方法/路径/请求ID/trace，技术nonce保存于各自command_deduplication并REQUIRES_NEW提交，65秒到期分批清理。重复401、nonce存储故障503。新Filter拥有本次路由及其单段路径别名；无身份先401、非规范路径拒绝403，其他内部能力仍由各自门禁负责。merchant旧Filter将同一路由交给独立Filter。验签成功后仅在服务端request attribute记录原路径，Controller再比对当前目标，禁止URL解码、矩阵参数或转发使未验证路径读取数据。没有跨库SQL、共享Entity或identity→content→identity反向调用。

identity显式注册ContentUserProfileClient与MerchantProfileCityClient，禁止自动重试、凭据日志与审计凭据回退。新配置为ray.internal.profile-counts.{caller,key-id,private-key}及profile-city同组；客户端尚未注入独立私钥时接口明确失败503。部署由集成方在独立受限env_file中提供RAY_INTERNAL_PROFILE_COUNTS_KEY_ID/PRIVATE_KEY、RAY_INTERNAL_PROFILE_CITY_KEY_ID/PRIVATE_KEY，content与merchant分别提供RAY_INTERNAL_PROFILE_COUNTS_TRUSTED_KEYS和RAY_INTERNAL_PROFILE_CITY_TRUSTED_KEYS；仓库未保存任何真实值。Spring OpenFeign超时为连接2秒/读取3秒。

本批不改330100/310100既有默认城市差异，仍见NEXT_IDENTITY_ALIGNMENT.md；所有公开请求只写城市偏好或只读本域事实，内部nonce是正常技术状态，不生成新业务记录或Outbox。IDEA可按上述独立配置注入测试服务身份；Gateway拒绝/internal保持原策略。实际VM更新、故障/回退恢复、只读边界及全量运行单体对比尚待本批后续门禁，阶段21未完成。

本地验收（2026-11-05）：`mvn -q -pl roamly-identity,roamly-content,roamly-merchant -am test '-Dstyle.color=never'` 退出0；关联模块共444项，0失败、0错误，30项既有环境集成测试跳过（infrastructure 7、identity 23），其余414项实际执行通过。本批11个新增测试类共35项全部执行，包括真实Feign签名与反序列化、匿名七字段、404先行、城市时序与已有资料更新、独立scope/nonce、重复及依赖故障、非规范/编码/矩阵参数拒绝、其他internal路径放行、服务端验签路径绑定；真实本地HTTP `/v3/api-docs` 与 `/doc.html` 通过，Swagger UI保持404。服务SQL/Entity隔离脚本及 `git diff --check` 通过。此记录仅代表本地验证，不代替VM部署、远程独立密钥注入、实际数据库结果和阶段21全量验收。
