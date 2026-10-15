# Platform申请媒体内部命令

updatedAt: 2026-10-15
status: 申请媒体和商户头像两段式命令均已完成VM验收

## 当前范围

本子项提供merchant入驻编排、管理端审核和头像替换所需的六个platform权威能力：

- `POST /internal/v1/business-media/application-draft-renewals`
- `POST /internal/v1/business-media/application-bindings`
- `POST /internal/v1/business-media/application-snapshots`
- `GET /internal/v1/business-media/applications/{applicationId}/media/{mediaId}/content`
- `POST /internal/v1/business-media/merchant-avatar-bindings`
- `POST /internal/v1/business-media/merchant-avatar-releases`

续租、申请绑定、头像准备绑定和旧头像释放是幂等命令，必须携带`Idempotency-Key`；快照和私有内容是无副作用查询，不接受幂等键。申请路径只接受`platform.media.application`，头像路径只接受`platform.media.merchant-avatar`。新`merchant-media-v2`身份同时具备两个范围；旧v1身份继续只允许申请媒体，便于现有merchant镜像平滑过渡。Gateway继续拒绝所有`/internal/**`和`/api/internal/**`。

## 数据与事务边界

platform仍是`business_media_asset`唯一写入者。merchant只传账号ID、申请ID、营业执照ID和有序经营图ID，不获得Entity、桶名、对象键或S3凭据。

私有内容读取先按platform自有元数据校验媒体为`BOUND`、所有者类型为`MERCHANT_APPLICATION`、所有者ID与请求申请一致，且用途只能是`LICENSE`或`GALLERY`；再从私有对象存储读取。platform只返回字节、权威MIME类型、长度和内联文件名，不返回桶名、对象键或凭据。对象存储不可用明确返回`OBJECT_STORAGE_UNAVAILABLE`，不得把缺失或过期投影降级为成功。

每个命令按媒体ID升序加锁，先完整校验所有引用，再在一个platform本地事务中续租或绑定。`command_deduplication`与业务修改同事务提交，键为调用服务、命令类型和业务幂等键；相同键及相同指纹返回首次结果，相同键及不同指纹返回`BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT`。失败命令不保留成功回执。

绑定只允许以下两种来源：

- 当前商户拥有、用途正确、尚未过期的`TEMPORARY`媒体；
- 已经绑定到同一`MERCHANT_APPLICATION`的媒体，用于安全重放或经营图排序刷新。

已删除、过期、跨商户、用途错误或绑定到其他业务的引用会使整组命令失败。对象存储不参与续租和绑定事务，因为这两个动作只修改元数据。

头像替换采用两段式本地命令。准备命令只校验上传者、`MERCHANT_AVATAR`用途、临时状态和有效期，并绑定新头像；旧头像保持可读。merchant成功提交`merchant_account.avatar_media_id`后才能调用释放命令。释放命令先校验新头像确实绑定到同一账号，再把仍归属该账号的旧头像标记`DELETED`；S3删除在本地事务提交后执行，失败只保留重试标记。这样不会在merchant提交失败时提前删除账号当前仍引用的头像。

## 当前验证

- platform单元测试覆盖有序快照和重复引用拒绝。
- OpenFeign真实HTTP测试覆盖正文签名、三条路径、字符串ID、禁用隐式重试以及不传播用户Token和`TX_XID`。
- platform真实MySQL/HTTP测试覆盖续租、相同命令重放、同键异载荷冲突、绑定、绑定重放、查询顺序、过期媒体整体回滚和失败回执回滚。
- 私有内容单元测试覆盖仅允许读取绑定到指定申请的经营媒体；客户端真实HTTP测试覆盖二进制字节和响应头解码。
- 实际OpenAPI声明四条内部路径、`ServiceIdentity`和完整错误响应集合；私有内容读取声明`image/*`成功响应。
- 本地真实MySQL/HTTP/OpenAPI运行测试共16项通过，其中platform 13项、clients 3项；私有内容在无对应对象时稳定返回503，证明所有权校验通过后仍对对象存储失败关闭。
- 2026-10-15新增头像准备/释放本地真实MySQL测试：准备后新旧头像均保持`BOUND`，释放后仅旧头像进入`DELETED`，两类命令重放保持首次结果，过期头像失败不留回执；platform 14项、clients 3项通过。
- `876ce7a`在VM完成18项签名内网检查，实际写入旧头像对象并确认释放后S3返回404、数据库清理标记清空；Gateway根路径和`/api`兼容路径继续拒绝两条内部命令。
- 回滚到旧`c51b3c8`镜像时两条头像路径不存在，恢复当前镜像后18项检查再次通过；随后platform停止/启动恢复仍保持573条审计事实、Nacos单健康实例、受限日志和仅Gateway公开18080。
- 提交`fb39fc0`已定向部署VM；使用权限0600的merchant专用服务身份，经platform内网真实完成10项检查，包括成功、重放、冲突、绑定事实、失败回滚和Gateway隔离。
- VM 11个容器健康且只有Gateway公开18080；platform只读根文件系统、无主机端口，近期日志无实际`ERROR`/`FATAL`或凭据标记。

## 尚未完成

- merchant公开入驻草稿、提交和查询已完成本地与VM真实链路验收；崩溃窗口自动收敛仍待实现。
- 成功响应前已完成platform绑定和merchant本地提交；两次提交之间的进程崩溃目前依靠相同请求重试向前恢复，自动扫描或Seata全局收敛尚未实现。
- 驳回后重新编辑所需的解绑定或受控重绑定规则需随管理端审核流程一起迁移。
- 私有内容读取已随`102eccb`定向部署VM，签名GET、申请与媒体归属、对象存储失败关闭及Gateway双路径隔离通过。回滚到`d9dfd7e`时新路径不存在且安全失败，恢复当前镜像后实际OpenAPI和原23项查询再次通过；未删除卷或降级数据库。
- 管理端公开内容接口已在后续merchant子项完成VM部署与回滚；实际已绑定对象的成功字节、MIME、长度、私有缓存和内联文件名均通过Gateway端到端验收。
- 商户头像公开`PUT /v1/merchant/account/avatar`已在merchant实现并完成VM验收；本地账号引用与Outbox同事务提交，释放回执支持进程中断后的相同请求恢复。platform内部命令和公开编排各自保留独立验收证据。

证据：`docs/verification/platform-media-commands.json`、`platform-deployment.json`和`docs/openapi/platform-deployed.json`。
