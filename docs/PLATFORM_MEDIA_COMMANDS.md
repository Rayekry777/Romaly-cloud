# Platform申请媒体内部命令

updatedAt: 2026-10-14
status: 已完成VM部署、真实内网签名与跨版本回滚验收

## 当前范围

本子项提供merchant入驻编排和管理端审核所需的四个platform权威能力：

- `POST /internal/v1/business-media/application-draft-renewals`
- `POST /internal/v1/business-media/application-bindings`
- `POST /internal/v1/business-media/application-snapshots`
- `GET /internal/v1/business-media/applications/{applicationId}/media/{mediaId}/content`

续租和绑定是幂等命令，必须携带`Idempotency-Key`；快照和私有内容是无副作用查询，不接受幂等键。四条路径均只允许具有`platform.media.application`范围的`roamly-merchant`服务身份访问，Gateway继续拒绝所有`/internal/**`和`/api/internal/**`。私有内容路径还必须精确匹配正整数申请ID和媒体ID。

## 数据与事务边界

platform仍是`business_media_asset`唯一写入者。merchant只传账号ID、申请ID、营业执照ID和有序经营图ID，不获得Entity、桶名、对象键或S3凭据。

私有内容读取先按platform自有元数据校验媒体为`BOUND`、所有者类型为`MERCHANT_APPLICATION`、所有者ID与请求申请一致，且用途只能是`LICENSE`或`GALLERY`；再从私有对象存储读取。platform只返回字节、权威MIME类型、长度和内联文件名，不返回桶名、对象键或凭据。对象存储不可用明确返回`OBJECT_STORAGE_UNAVAILABLE`，不得把缺失或过期投影降级为成功。

每个命令按媒体ID升序加锁，先完整校验所有引用，再在一个platform本地事务中续租或绑定。`command_deduplication`与业务修改同事务提交，键为调用服务、命令类型和业务幂等键；相同键及相同指纹返回首次结果，相同键及不同指纹返回`BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT`。失败命令不保留成功回执。

绑定只允许以下两种来源：

- 当前商户拥有、用途正确、尚未过期的`TEMPORARY`媒体；
- 已经绑定到同一`MERCHANT_APPLICATION`的媒体，用于安全重放或经营图排序刷新。

已删除、过期、跨商户、用途错误或绑定到其他业务的引用会使整组命令失败。对象存储不参与续租和绑定事务，因为这两个动作只修改元数据。

## 当前验证

- platform单元测试覆盖有序快照和重复引用拒绝。
- OpenFeign真实HTTP测试覆盖正文签名、三条路径、字符串ID、禁用隐式重试以及不传播用户Token和`TX_XID`。
- platform真实MySQL/HTTP测试覆盖续租、相同命令重放、同键异载荷冲突、绑定、绑定重放、查询顺序、过期媒体整体回滚和失败回执回滚。
- 私有内容单元测试覆盖仅允许读取绑定到指定申请的经营媒体；客户端真实HTTP测试覆盖二进制字节和响应头解码。
- 实际OpenAPI声明四条内部路径、`ServiceIdentity`和完整错误响应集合；私有内容读取声明`image/*`成功响应。
- 本地真实MySQL/HTTP/OpenAPI运行测试共16项通过，其中platform 13项、clients 3项；私有内容在无对应对象时稳定返回503，证明所有权校验通过后仍对对象存储失败关闭。
- 提交`fb39fc0`已定向部署VM；使用权限0600的merchant专用服务身份，经platform内网真实完成10项检查，包括成功、重放、冲突、绑定事实、失败回滚和Gateway隔离。
- VM 11个容器健康且只有Gateway公开18080；platform只读根文件系统、无主机端口，近期日志无实际`ERROR`/`FATAL`或凭据标记。

## 尚未完成

- merchant公开入驻草稿、提交和查询已完成本地与VM真实链路验收；崩溃窗口自动收敛仍待实现。
- 成功响应前已完成platform绑定和merchant本地提交；两次提交之间的进程崩溃目前依靠相同请求重试向前恢复，自动扫描或Seata全局收敛尚未实现。
- 驳回后重新编辑所需的解绑定或受控重绑定规则需随管理端审核流程一起迁移。
- 私有内容读取已随`102eccb`定向部署VM，签名GET、申请与媒体归属、对象存储失败关闭及Gateway双路径隔离通过。回滚到`d9dfd7e`时新路径不存在且安全失败，恢复当前镜像后实际OpenAPI和原23项查询再次通过；未删除卷或降级数据库。
- 管理端公开内容接口已在后续merchant子项完成VM部署与回滚；实际已绑定对象的成功字节、MIME、长度、私有缓存和内联文件名均通过Gateway端到端验收。

证据：`docs/verification/platform-media-commands.json`、`platform-deployment.json`和`docs/openapi/platform-deployed.json`。
