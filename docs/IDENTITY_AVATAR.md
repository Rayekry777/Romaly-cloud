# 消费者头像替换与恢复

2026-11-05状态：已实现。公开`PUT /v1/users/me/avatar`保留`AvatarUpdateDTO(mediaId)`、`Result<CurrentUserProfileVO>`和`UserController_updateAvatar`，消费者先鉴权再校验正文；仅identity写`user.icon/avatar_media_id`，仅platform写`media_asset`。源码、本地测试、实际OpenAPI、真实MySQL/对象/XXL故障恢复和跨版本回滚门禁均已完成。

业务校验按单体顺序：用户存在、正Long媒体ID、目标媒体存在/所有权/头像路径用途/已绑定/临时有效期/残留绑定，再验证旧头像仍属于当前用户业务。错误保持404 MEDIA_NOT_FOUND、403 MEDIA_NOT_OWNED及409 MEDIA_PURPOSE_MISMATCH/MEDIA_ALREADY_BOUND/MEDIA_EXPIRED。用途只允许`/media/user/avatar/{userId}/`，绑定类型3；已提交同头像的新公开请求仍409，不将内部重试幂等扩展为公开重复成功。旧媒体按单体的status/type/bound_id校验和删除，不新增历史owner列限制；若历史user引用的目标恰好仍是TEMP，单体允许正常绑定且跳过同ID旧媒体校验/删除，本实现保留该边界。

独立内部scope为`platform.media.user-avatar`，caller仅`roamly-identity`，新增专用签名客户端和Filter，不借用审计、商户或动态媒体权限。四个POST入口为`/internal/v1/user-avatar-media/binding-preparations|binding-commits|binding-rollbacks|binding-snapshots`。操作DTO均绑定operation/user/target/previous四组引用；前三种命令幂等键为固定operationId与阶段后缀，snapshot不带幂等键。无外部Bearer、XID或查询串；nonce独立提交，验签原路径作为服务端属性再次检查。

identity V3 `user_avatar_change`保存持久操作意图，单用户唯一active操作；本地用户锁与lease token/数据库到期时间共同防止迟到请求越过恢复者。HTTP不在数据库事务内。platform V7 `media_user_avatar_binding`保存不可变目标路径、原临时有效期和操作历史，固定升序锁媒体，短事务prepare绑定新头像但保留旧头像。identity短事务仅更新头像两列并将意图改为LOCAL_COMMITTED，再请求platform commit标旧媒体删除，收到确认后DONE才返回成功；对象删除由已有清理任务事务外重试。

两个恢复表均以固定operation_id为主键，保存user/media/previous引用、阶段与创建更新时间；identity另有previous_icon/storage_path/lease_token/lease_until及`stage,lease_until,operation_id`恢复索引，使用数据库时间60秒租约；platform另有storage_path/original_expire_time。生成列active_user_id/active_owner_id的唯一索引仅约束未完成操作，历史终态不阻塞新头像。阶段CHECK限制identity为INTENT/LOCAL_COMMITTED/ABORTING/DONE/ABORTED，platform为PREPARED/COMMITTED/ROLLED_BACK；不声明跨库外键。两表已登记`docs/service-technical-tables.json`，业务表仍由原服务唯一写入。

prepare超时或本地写未知时先读取本地阶段；未提交意图进入ABORTING，platform rollback恢复原expiry且不得延长。rollback收到未知op也保存ROLLED_BACK墓碑，迟到prepare不能再次绑定；本地LOCAL_COMMITTED只能向前commit。租约过期恢复由XXL-JOB有限批次执行，重新领取token后禁止旧前台提交；新公开请求遇到未完成意图明确503，完成后可正常重试。终态历史保留，恢复不依赖内存或反向HTTP，不产生尚未发生的头像变化事件。

配置采用新Feign context `userAvatarMediaClient`，仅显式注册此客户端，禁自动重试和凭据日志；连接2秒/读取3秒。identity使用独立`RAY_INTERNAL_USER_AVATAR_KEY_ID`、`RAY_INTERNAL_USER_AVATAR_PRIVATE_KEY`，platform信任只允许caller roamly-identity及唯一scope platform.media.user-avatar；空信任默认拒绝，未配置独立私钥明确失败503。恢复handler `identityAvatarRecovery`已在远程XXL-JOB注册为5秒固定间隔任务并复用现有identity执行器，单轮最多100个候选。真实凭据不入库、不入Git，不使用审计或其他媒体用途的私钥回退。

本地验证（2026-11-05）：Java21/Maven3.9.11环境下，`mvn -q -pl roamly-identity,roamly-platform -am compile '-Dstyle.color=never'`通过；聚焦`test '-Dtest=*Avatar*,IdentityProfile*' '-Dsurefire.failIfNoSpecifiedTests=false'`通过46项，0失败、0错误、0跳过。随后补充当前XXL/HTTP trace上下文优先用于签名，避免Feign observation改变trace ID；定向重跑`IdentityAvatarMediaAuthorityTest,UserAvatarClientRuntimeTest`共6项通过，含1项新trace用例。累计唯一用例47项，其中9个新头像测试类33项、既有资料回归14项。覆盖单体校验顺序、已BOUND重提、历史TEMP自引用/旧owner异常、旧缺失/绑定损坏、原expiry恢复、取消墓碑、租约/CAS及事务回滚调用、已提交只前进、依赖失败、精确回执与错误消息、真实Feign四阶段签名和大ID、两个随机端口应用的真实OpenAPI/Knife4j/认证顺序、编码别名与验签正文。服务归属检查与`git diff --check`通过。没有新增/升级依赖；仍使用现有Java21、Boot4及已解析组件组合。

VM验证（`f9cfa09`）：12组检查覆盖真实Gateway上传与PUT、私有八字段响应、对象字节、type=3绑定、旧媒体删除与公开重复409；用户/Long/归属/用途/绑定/过期/残留及认证先于正文，历史owner异常和TEMP自引用保持单体边界；四个签名阶段、唯一活动owner、原有效期恢复、取消墓碑、回执引用完整性、重放/跨scope/别名/Bearer/Gateway拒绝；identity重启的INTENT、LOCAL_COMMITTED只前进、platform停机后的XXL失败与恢复；两个真实MySQL连接租约竞争仅一胜者、陈旧令牌事务回滚；identity V3/platform V7、实际OpenAPI/Knife4j、双向1142、旧镜像在新结构上回退及当前恢复、23组件和夹具清零。证据见[identity-avatar.json](verification/identity-avatar.json)。

未验证：全新空库迁移、真实进程强杀、断电、多JVM实例租约竞争、TLS和阶段21全量单体运行对比；受控服务停止与持久阶段注入已验证恢复逻辑，但不能替代这些运行韧性范围。
