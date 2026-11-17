# Platform消费者公开媒体对齐

updatedAt: 2026-10-19
status: 公开内容读取与动态媒体摘要均已完成VM验收

## 对齐范围

单体在上传消费者点评图片后返回`/media/user/review/{userId}/{year}/{month}/{uuid}.png`，并通过静态资源处理器匿名提供内容。微服务保留该原始根路径、公开读取语义和七天公开缓存，不把它改成`/api/v1/**`接口，也不改变上传接口返回的相对路径。

Gateway只按GET和固定六段路径转发：

```text
GET /media/user/{purpose}/{ownerUserId}/{year}/{month}/{filename}
```

`/api/media/**`、额外路径段和其他HTTP方法均不匹配此路由；`/internal/**`隔离规则不变。这是单体静态资源兼容路径，因此不加入OpenAPI。

## 权威数据与读取规则

- platform按完整`storage_path`查询自有`media_asset`，该列已有唯一约束`uk_media_storage_path`。
- `TEMPORARY`和`BOUND`媒体可读取，保持上传完成后即可预览及点评绑定后继续展示的单体结果。
- `DELETED`或未知路径统一返回404；即使对象存储清理尚未完成也不能继续读取。
- 对象字节只从platform私有SeaweedFS S3读取，Gateway和调用方不获得桶、对象键或凭据。
- 响应MIME使用platform元数据中上传校验后的权威值；返回准确长度、`Cache-Control: public, max-age=604800`和`X-Content-Type-Options: nosniff`。
- 对象存储失败返回503，不返回空内容、占位图片或过期投影。

## 事务与接口边界

公开读取是只读操作，不写业务表、Outbox或命令回执，不加入Seata事务。上传和删除仍使用既有`POST/DELETE /v1/media/images`；删除先提交`DELETED`状态，再清理对象，因此公开读取以数据库状态失败关闭。

动态详情另通过content专用的`POST /internal/v1/post-media/summaries`批量读取元数据。该接口使用独立`platform.media.post-read`服务范围，只接受最多9个正整数字符串ID，按请求顺序返回字符串ID、相对路径、MIME与尺寸，并跳过已不存在的历史引用。它不读取对象字节、不改变媒体状态、不携带外部Bearer、Seata上下文或命令幂等键；Gateway继续拒绝所有`/internal/**`路径。

## 验证结果

- Gateway路由测试3项通过，包含固定路径转发、`/api`变体、额外路径段和非GET拒绝。
- platform消费者媒体内容测试3项通过，覆盖正常字节、删除/未知404及对象存储503。
- platform及上游模块测试37项通过，其中16项显式运行时集成测试按环境条件跳过；其余零失败。
- platform镜像`3c41528`完成现有审计、经营媒体、点评媒体、签名、MySQL和SeaweedFS全套回归；真实内容直连验证通过。
- Gateway镜像`74cd64e`完成健康、内部路径404、已迁移merchant路由200、未迁移product上游503和未知路径404检查。
- 真实`18080`端到端上传后，根路径匿名GET返回相同字节、MIME、长度、七天公开缓存和`nosniff`；`/api`变体、额外路径段和POST被拒绝，删除后与未知路径均为404。
- platform镜像`c662572`完成动态媒体摘要8项VM检查：专用content身份、顺序保持、缺失引用跳过、最小字符串ID DTO、非法/重复ID、无签名、跨范围、Gateway隔离和夹具清理均通过；实际OpenAPI路径为20个。
- 上一`5b87acb`镜像回退和当前镜像恢复均成功；1066条审计、159条媒体资产、82条点评恢复状态及幂等回执保持，数据库未从V4降级。恢复后merchant→RocketMQ→platform形成真实父子Span，七个Prometheus目标UP且相关运行日志无错误。
- VM只有Gateway公开18080；platform无主机端口，数据库与对象存储卷未删除。

## 尚未实现

- 过期临时媒体和对象删除失败的XXL-JOB自动清理。
- 商品与其他消费者媒体类型的绑定及公开展示。
- CDN、条件请求和多副本对象存储；这些不属于当前单体行为对齐的前置条件。

证据：`docs/verification/platform-public-consumer-media.json`、`platform-review-media.json`、`platform-deployment.json`与`gateway-deployment.json`。


## 动态媒体写入前置（已实现）

platform V5增加独立`media_post_binding_state`，并为content提供动态媒体准备、提交、回滚和状态查询。调用身份在既有`platform.media.post-read`之外新增`platform.media.post-write`，命令要求幂等键且签名绑定正文；查询禁止幂等键。准备只接受owner名下、用途为POST、未过期且未绑定的临时媒体，并保留当前绑定；content本地提交后才删除目标集合之外的旧媒体。

VM已执行V5并完成11项专项检查：专用身份、最小摘要、顺序与缺失引用、参数校验、无签名及跨范围拒绝、准备/回滚/提交/权威快照、幂等重放与指纹冲突、绑定归属、Gateway隔离和夹具清理。content真实更新又验证提交窗口恢复与旧媒体删除；platform镜像为`4c30a7e`，无主机端口，状态为“已实现”。无人值守扫描恢复仍归阶段20。
