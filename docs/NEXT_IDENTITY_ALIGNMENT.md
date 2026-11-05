# Identity剩余资料接口设计准备

2026-11-05状态：三个公开接口均已实现并完成VM验收。公开资料与城市偏好证据见`verification/identity-profile-city.json`，头像的identity V3/platform V7、真实对象、XXL恢复、租约栅栏及跨版本回滚证据见`verification/identity-avatar.json`。下文保留实施前的业务口径与设计决策，完成状态以根契约、运行OpenAPI和上述证据为准。

## 三个公开接口及单体业务口径

| 方法与路径 | 原运行时operationId | 请求与响应 | 归属 |
|---|---|---|---|
| `PUT /v1/users/me/avatar` | `UserController_updateAvatar` | 正文`AvatarUpdateDTO(mediaId)`；返回`Result<CurrentUserProfileVO>` | identity编排，platform唯一写媒体 |
| `PUT /v1/users/me/city-preference` | `UserController_updateCityPreference` | 正文`CityPreferenceUpdateDTO(cityCode)`；成功204无响应体 | identity写本人资料，merchant权威验证城市 |
| `GET /v1/users/{userId}/profile` | `UserController_profile` | 匿名公开`Result<PublicUserProfileVO>` | identity组装自有资料，content提供当前统计 |

原注解operationId分别为`updateCurrentUserAvatar`、`updateCurrentUserCityPreference`、`getUserProfile`；identity的`stableRuntimeOperationIds`会发布`Controller_method`，不能仅按注解值验收。公开方法名称和原映射需在运行OpenAPI最终复核。

单体入口位于`Roamly/ray-server/src/main/java/com/ray/controller/UserController.java`；核心行为位于`UserProfileServiceImpl`，请求和响应位于`ray-pojo`。微服务已有同名Controller/Service仅迁移部分本人资料能力，不能直接复制单体包含外域Mapper的实现。

### 公开资料

`PublicUserProfileVO`仅七字段：字符串`id`、`nickName`、`icon`、`gender`、long型`followee`、`fans`、`postCount`。不返回手机号、生日、城市、安全状态、Token、密码摘要或媒体内部对象键。性别资料缺失或值未知时为`UNDISCLOSED`；用户不存在为404 `USER_NOT_FOUND`。

先由identity确认用户存在，再取本地资料和content统计；缺失用户不触发content。关注数直接统计`follow.user_id`，粉丝数直接统计`follow.follow_user_id`，动态数仅统计`post.user_id`且`status=0`，不额外按目标账号、分区、门店或城市状态过滤。无关系时为0，不把依赖失败或响应缺字段伪装为0。

此GET在单体为公开接口，并非可选认证接口：匿名可读，也不因为携带无效消费者Bearer而主动新增登录校验。身份私有资料入口仍必须鉴权。当前`IdentityWebConfiguration`已经排除`/v1/users/{userId}/profile`，实现时还要用`@SecurityRequirements`及OpenAPI定制显式清除公开接口安全要求；需回归模板排除对`/me/profile`的匹配和Service保护，不能顺带扩大匿名范围。

### 城市偏好

DTO保持`@NotBlank`及`^[A-Za-z0-9_-]{1,16}$`，不额外trim或收窄为六位数字。HTTP拦截器先验证当前消费者，随后正文校验；单体Service先验证城市存在且启用，再调用`requireUserId()`并要求已有`user_profile`，最后只更新`current_city_code`。资料缺失保持404 `USER_PROFILE_NOT_FOUND`，不能自动创建；未知或停用城市保持404 `CITY_NOT_FOUND`。成功后返回204，城市不增加到个人资料VO。

merchant城市验证应处于本地写事务之前，避免持有identity行锁进行HTTP。城市在权威读取后被停用属于原“先查再写”已有时序窗口，不能凭新接口假定获得跨库锁；权限或依赖不可用时不写本地成功。多次偏好更新仍保持原最后提交生效，不增加公开幂等键或额外业务冲突。

### 消费者头像

DTO保持字符串`mediaId`的`@NotBlank`及`^[1-9]\\d*$`，正Long上界由原`IdUtils`解析；不能将大ID先转JSON浮点数。原顺序为当前消费者、锁定user、校验临时媒体、更新`user.icon`与`avatar_media_id`、绑定新媒体、标记旧媒体删除，数据库整体成功后再清理旧对象。

媒体校验保持404 `MEDIA_NOT_FOUND`、403 `MEDIA_NOT_OWNED`、409 `MEDIA_PURPOSE_MISMATCH`/`MEDIA_ALREADY_BOUND`/`MEDIA_EXPIRED`，且用途仅接受`/media/user/avatar/{userId}/`；历史`/blogs/**`不能用于头像。消费者绑定类型固定`USER_AVATAR=3`，状态0临时/1绑定/2删除。用户已提交的同一头像再次普通提交，仍应按单体“临时媒体已绑定”冲突处理；内部恢复重放与新的公开重复请求必须区分，不能直接复制商户头像的公开重放分支而改变业务。

`CurrentUserProfileVO`保持现有八字段：`id,nickName,icon,phone,gender,birthday,nicknameEditable,nicknameEditableAt`，其中`icon`是兼容相对路径，不改成商户私有内容地址。更换头像不改变昵称限频或生日校验。业务成功时必须同时有正确user引用和platform绑定；旧对象物理删除失败可以保持原“标记删除、后台重试”口径，不要求对象存储删除成功才返回。

## 可复用的现有代码

| 现有文件/方法 | 可复用范围与限制 |
|---|---|
| identity `com.ray.controller.UserController`、`UserProfileService`、`UserProfileServiceImpl` | 复用本人资料响应组装、性别默认及昵称限频；新增编排宜独立Service，最终由同一人集中接入口。 |
| identity `UserMapper.selectByIdForUpdate`、`UserProfileMapper`、`User.avatarMediaId/icon`、`UserProfile.currentCityCode` | 自有表和锁已存在，无需外域Mapper；user当前无version，不能照抄商户version更新，需行锁/CAS和独立恢复序号设计。 |
| identity `SaTokenCurrentUserProvider`、`IdentityWebConfiguration` | 复用登录域、公开路径和稳定运行时operationId；当前Application只显式注册`PlatformAuditClient`，新Feign必须显式加入，不能扫描所有客户端。 |
| platform `ConsumerMediaService.upload/readPublic/deleteTemporary`、`ConsumerMediaRepository.find/findAll`、`ConsumerMediaAsset` | USER_AVATAR上传及兼容公开内容已存在；消费者头像已通过独立V7绑定/释放协议实现，未复用写`business_media_asset`的商户头像命令。 |
| platform `ConsumerMediaService.prepare/commit/rollback/snapshot`及post同类方法 | 可参考短事务、保存准备快照、命令指纹、固定操作ID和对象事务外清理；应新增avatar专用类/方法，避免扩大点评/动态用途范围。 |
| platform `PlatformMediaCleanupService.cleanupOnce`与XXL-JOB `platformMediaCleanup` | 已能清理status=2且expire_time非空的消费者对象；新头像旧文件可沿用此重试生命周期。 |
| merchant `InternalPostPlacementService.requireEnabledCity`、`CityMapper` | 城市启用SQL和404可复用；现有content城市Controller/客户端/Filter只允许六位数字，不能直接承接16字符资料DTO。 |
| content `FollowMapper`、`ContentPostMapper`及自有`follow/post` | 三个精确COUNT可新建只读Repository复用这些表，不需要identity回查；现有content尚无本次内部统计Controller或服务身份Filter。 |
| infrastructure `ServiceRequestProof`、`JdbcCommandDeduplication`、`JdbcOutbox`、`XxlJobTrace` | 复用签名、nonce/命令幂等、已提交事件与调度追踪；Outbox不得伪造尚未提交的头像变化事实。 |
| merchant `MerchantAvatarTransaction/ChangeStore`、`MerchantReviewMediaRecoveryService/Job`、`ReviewMediaChangeStore` | 仅作为CAS、本地提交事实与后续确认恢复的参考。商户账号、媒体表、用途、权限和响应均不能直接套给消费者。 |

## 建议新增的最小内部契约

以下名称、路径和scope已按设计固化并完成运行验收。所有调用带服务签名、请求ID和traceparent，不透传外部Authorization或Seata XID；只读调用无Idempotency-Key、正文或查询串，写命令用独立业务幂等键。独立scope和凭据仅允许`roamly-identity`，不借用商户头像或content现有签名权限。

| 所有者 | 建议方法/路径 | 建议scope | 最小DTO |
|---|---|---|---|
| content | `GET /internal/v1/users/{userId}/profile-counts` | `content.user-profile.read` | `UserProfileCounts(userId,followee,fans,postCount)`；三个计数响应必填且非负，禁止缺字段按0。 |
| merchant | `GET /internal/v1/cities/{cityCode}/profile-availability` | `merchant.city.profile-read` | `EnabledCitySnapshot(code)`；路径采用与公开DTO相同1–16字符约束，缺失/停用404。 |
| platform | `POST /internal/v1/user-avatar-media/binding-preparations` | `platform.media.user-avatar` | `UserAvatarBindingCommand(operationId,ownerUserId,mediaId,previousMediaId)`。 |
| platform | `POST /internal/v1/user-avatar-media/binding-commits` | 同上 | `UserAvatarOperationCommand(operationId,ownerUserId)`。 |
| platform | `POST /internal/v1/user-avatar-media/binding-rollbacks` | 同上 | 同上。 |
| platform | `POST /internal/v1/user-avatar-media/binding-snapshots` | 同上 | 同上；权威只读快照不接收幂等键。 |

头像响应建议统一`UserAvatarBindingSnapshot(operationId,ownerUserId,state,mediaId,storagePath,previousMediaId)`，状态仅`PREPARED/COMMITTED/ROLLED_BACK`；媒体相对路径只服务identity账号引用，不返回Entity、完整对象键或临时签名URL。客户端严格核对operation/user/media/previous四组引用和状态；缺失、错配或未知状态不得更新user。目标有效期等恢复细节保存在platform内部，不必暴露到DTO。

content统计接口只读取本域表，不调用identity验证用户是否存在，避免`identity→content→identity`循环；identity已负责公开用户存在性。统计失败、签名/nonce基础设施失败或响应无效统一按新依赖503明确失败。三个COUNT可在content本地只读事务内取得一致快照，但不得要求分布式事务锁住identity用户行。

merchant新城市scope使用独立key配置或在明确范围内新增信任，不能把identity加入现有`merchant.city.content-read`并同步放宽所有content路径。platform可参考`InternalMediaFilter`和ReviewMedia客户端的正文签名、路径白名单、禁重试和禁凭据日志；独立avatar Filter/Controller可减少对既有共享类的并行冲突。content首次增加内部服务门禁也必须默认拒绝未知`/internal/**`。

## 头像跨服务提交与恢复边界

建议采用可持久恢复的准备/本地提交/平台确认协议，不把HTTP、S3或消息发送放入长数据库事务或Seata。

1. identity验证消费者并以当前user为范围串行领取持久操作意图，记录固定operationId、目标mediaId、预期旧mediaId/路径及阶段。操作意图必须在远程prepare之前持久化；仅靠user提交后Outbox不足以发现“prepare成功后进程崩溃、user尚未提交”的孤立绑定。意图属于技术恢复记录，不能发布为已发生的头像变化事件。
2. platform在自身短事务按固定顺序锁头像恢复状态与媒体，验证目标所有权、用途、临时状态/未过期和预期旧绑定，保存原有效期，准备新头像但保留旧媒体；内部幂等沿用operationId，不能因网络重试生成新操作。数据库锁不得跨HTTP持有。
3. identity短事务锁user，核对预期旧头像未变，原子更新`icon`和`avatar_media_id`，并将本地操作标记为已提交、追加真实已提交Outbox事实（若本批使用领域事件）。当前user无版本字段，采用行锁/CAS和单调恢复序号，不能用毫秒时间戳假装并发版本。
4. identity请求platform commit；platform只在本地确认新绑定后把旧头像标status=2供清理，原绑定审计字段保留，对象删除在事务外进行。确认回执落本地后完成操作；HTTP成功前确保新头像引用和绑定均已确认。
5. prepare明确失败时不更新user；本地事务明确回滚时执行platform rollback，仅恢复本次新增绑定，保留旧头像。恢复临时媒体应还原prepare前的原expire_time，不能顺便延长上传有效期；已过期可由既有清理任务继续处理。
6. HTTP超时或提交结果未知时先读持久状态及远端snapshot，不能按超时直接回滚或假定成功。本地已提交必须向前完成平台commit，不能把user回滚到旧头像后又重放旧提交；本地未提交且确认不会提交后才允许rollback。
7. 身份服务崩溃、prepare回包丢失、平台commit成功但回执丢失均由相同operationId恢复；需XXL-JOB有限批次、租约/栅栏与重试，防止后台rollback同前台user提交竞争。正在恢复的同用户新头像请求应先完成旧操作或明确冲突，不能覆盖唯一恢复快照。
8. 平台不能因PREPARED超过某时间自动删除/回滚：identity可能已经提交但确认未送达。平台也不能在自己的事务中反向调用identity；编排和补偿归identity，防循环调用。新公开请求与内部恢复幂等必须分别验证。

可新增identity技术表保存头像操作意图/提交阶段及platform专用头像绑定恢复表，形式参照既有media_review_binding_state，但不修改旧Flyway文件；确切表名、唯一约束、索引、下一迁移版本、恢复租约与单调版本在实现前确定。若选择复用command_deduplication，必须证明可表示未完成意图、fencing与未知结果，不能把它当只有成功结果的简单缓存。

## 建议文件分工与依赖顺序

| 并行任务 | 拟新增/修改文件范围 | 依赖与集中整合点 |
|---|---|---|
| A：content统计 | api新增`UserProfileCounts`；clients新增`ContentUserProfileClient/Configuration`；content新增内部Controller/Filter/Repository与测试 | 独立定义只读scope、最小统计与无循环调用；不改identity Controller。 |
| B：merchant城市 | api新增`EnabledCitySnapshot`；clients新增`MerchantProfileCityClient/Configuration`；merchant新增专用内部Controller/门禁与测试，复用启用城市查询 | 保留1–16字符、CITY_NOT_FOUND、只读边界；避免修改既有content六位数字协议。 |
| C：platform头像 | api新增三种avatar协议record；clients新增`UserAvatarMediaClient/Configuration`；platform新增专用绑定Service/Repository/Controller/Filter、Flyway和测试 | 先确定operation状态/DTO/scope；复用消费者media_asset与对象清理，不触碰商户头像逻辑。 |
| D：identity编排和集成 | 新增`IdentityPublicProfileQueryService`、`IdentityCityPreferenceService`、`IdentityAvatarService/Transaction/ChangeStore/RecoveryService/Job`及测试；统一修改`UserController`、Application Feign列表、配置、Web/OpenAPI、必要Flyway与部署脚本 | A/B/C冻结契约后实现，最后由同一人集中接三个入口和共享UserProfileService响应组装，避免多人改同一Controller/Service。 |

可先验收公开profile与城市偏好两个较小批次，再单独完成头像恢复批次；每次可运行服务变更均按现有工作流执行本地测试、实际OpenAPI、VM定向更新与回退恢复，代码/文档/数据说明/运行证据全部同步后才能标已实现。此处只是文件拆分建议，不预先记录任何完成提交。

## 已确认风险与待核对项

- 已有默认城市差异：单体`UserProfileServiceImpl.currentCityCode`缺失回退为`330100`；cloud `InternalConsumerServiceImpl.contentProfile`回退为`310100`，而identity V1的`user_profile.current_city_code`列默认仍为`330100`。这是既有差异待核查，需要对照种子、配置、注册写入和真实运行基线；本设计不选择业务默认、不擅自修复，也不把新城市偏好接口当作修复入口。
- 现有content城市路径限制六位数字，而本次公开DTO允许16字符，已确认不能直接复用原客户端。城市大小写、数据库排序规则及非法输入与未登录组合仍需运行基线确认。
- 公开资料匿名语义、私有`/me/profile`模板匹配、性别未知值、无效Bearer、已删除账号/孤立关注事实及计数Long精度需要专项回归；不能将资料聚合误改为身份状态治理。
- 头像持久恢复、用户锁范围、同媒体重复、过期边界、旧媒体损坏、platform/identity停止、XXL恢复和双连接租约竞争已完成本地与VM验收；真实进程强杀、断电、多JVM实例竞争和TLS仍未验证，不能由受控停止与阶段注入外推。
- 新scope、服务身份密钥、nonce存储、防重放、只读凭据和服务网络均需独立配置/验收；不能将现有审计私钥或外部Bearer作为新的媒体/统计授权。
- 全量运行单体对比、跨服务同时变更的观察一致性、进程强杀/断电、多实例租约竞争及TLS仍属后续验收。本文件不将阶段21或22标记完成。
