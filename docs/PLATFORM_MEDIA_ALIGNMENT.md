# Platform经营媒体对齐

updatedAt: 2026-10-15
status: 临时媒体、申请命令、头像两段式内部命令和XXL-JOB清理已完成VM验收

## 当前范围

本子项只迁移单体已有的三个公开接口：

- `POST /v1/merchant/business-media/images`
- `GET /v1/merchant/business-media/images/{mediaId}/content`
- `DELETE /v1/merchant/business-media/images/{mediaId}`

公开路径、响应信封、字符串业务ID、错误码、图片规则、角色/状态约束、24小时临时有效期、私有缓存响应头和删除幂等语义保持不变。25项隔离单体真实场景保存在`docs/baseline/business-media-samples.json`。

## 服务与数据边界

- platform独占写入`roamly_platform.business_media_asset`，不读取merchant数据库、Redis会话或商品数据库。
- merchant通过`GET /internal/v1/merchants/session`返回最小权威摘要。内部调用携带服务签名、请求ID和追踪上下文，任何超时、熔断或未审查下游错误均失败关闭为503。
- 图片二进制只进入SeaweedFS私有`roamly-business`桶。S3凭据只存在VM权限0600文件，应用配置无默认密钥。
- platform只传ID和最小DTO，不共享Entity、Mapper、密码、Token、手机号或密钥。

## 事务与补偿

上传先在数据库事务外写S3对象，再用单条短数据库操作保存临时元数据。数据库写失败会尝试删除刚写入的对象；补偿删除仍失败时只记录不含对象键和凭据的受限警告。文件调用不进入Seata事务。

删除在platform本地行锁事务中校验所有权和状态，将`TEMPORARY`条件推进为`DELETED`并提交；之后才删除S3对象。对象删除成功后清空`expires_at`重试标记，失败则保留标记。重复删除已删除媒体返回204；已绑定媒体返回`BUSINESS_MEDIA_ALREADY_BOUND`。

读取重新获取当前merchant权威会话，校验上传者和生命周期后读取私有对象。绑定到商品的媒体需要product权威权限；product尚未实现时明确返回`PRODUCT_AUTH_SERVICE_UNAVAILABLE`，不会用旧投影或仅凭上传者身份放行。

## 冻结业务规则

- 图片最大10MiB，宽高均为320至8192像素。
- 只允许JPEG、PNG和WebP，扩展名、声明MIME、文件签名和解码结果必须一致。
- `LICENSE`和`GALLERY`只允许`VISITOR`且账号状态为`NOT_APPLIED`或`REJECTED`。
- `VOUCHER_COVER`和`VOUCHER_DETAIL`只允许已激活、有门店且角色为`TENANT`或`MANAGER`的账号。
- `MERCHANT_AVATAR`允许当前有效merchant账号上传；platform提供准备绑定和提交后释放旧头像的内部命令，已由merchant公开头像编排使用并完成VM验收。
- 对象键由platform生成，客户端文件名只保存清理后的末段，不参与路径。

## 验证

- 隔离单体25项真实场景通过，证据不保存Token或手机号。
- `BusinessImageInspectorTest`与`BusinessMediaServiceTest`共7项通过。
- platform真实MySQL/HTTP/OpenAPI运行测试11项通过；Flyway保持V2，三个媒体operationId、Bearer安全声明和响应状态集合与基线一致。
- AWS SDK for Java 2固定为2.55.14；依赖树、完整platform测试、打包、Python语法和服务边界检查在提交前执行。
- 提交`882b7b5`在VM通过25项真实Gateway对齐场景；数据库只新增一条有效元数据，删除后状态和重试标记正确，S3对象经签名读取为404。
- 11个容器健康且只公开Gateway 18080；platform容器只读根文件系统、无主机端口，最近受限日志无ERROR/FATAL。
- 提交`fb39fc0`在VM通过申请媒体续租、绑定、快照、幂等重放、冲突和失败回滚等10项内网检查；原公开媒体与审计链路回归继续通过。

## 尚未实现

- 入驻草稿媒体续租、提交绑定、快照内部命令及merchant公开入驻已完成VM验收；崩溃窗口自动收敛和驳回后重新编辑规则仍未实现。
- 商户头像公开编排、merchant本地恢复记录和公开端到端对齐；platform内部准备/释放命令已完成VM、S3对象删除和回滚恢复验收。
- 商品封面/详情绑定、商品权限读取与公开商品媒体读取。
- 过期临时对象和删除失败对象的清理已实现：`platformMediaCleanup`每轮对经营媒体和消费者媒体各处理最多100条，条件推进状态后在事务外删对象，失败保留原重试标记。V4补充经营媒体的`status,expires_at,id`全局清理索引；消费者媒体复用既有同序索引。VM已验证执行器注册、整点串行任务、两类真实对象删除、SeaweedFS中断失败、恢复重试和重复触发空批次；指标、告警和其他服务任务仍待阶段20后续实现。

证据：`docs/verification/business-media.json`、`platform-media-commands.json`、`platform-media-cleanup.json`、`platform-deployment.json`、`seaweedfs-deployment.json`和`docs/openapi/platform-deployed.json`。

内部命令的锁顺序、幂等与事务边界见`docs/PLATFORM_MEDIA_COMMANDS.md`。
