# 商品媒体内容对齐记录

## 当前状态

公开 `GET /v1/voucher-products/{productId}/media/{mediaId}/content` 已完成本地与虚拟机验收，当前状态为“已实现”。阶段12其余商品管理、审核、补贴、库存、销量和交易内部能力仍在开发中。

## 业务规则

- 接口匿名公开，商品不存在或 `review_status` 不是 `APPROVED` 时返回 `404/VOUCHER_MEDIA_NOT_FOUND`。
- 商品下架、售罄、未到销售时间、已过销售时间或门店停用不阻止已审核商品的图片读取，保持单体实际规则。
- platform 只允许读取状态为 `BOUND`、`owner_type=VOUCHER_PRODUCT`、`owner_id` 等于路径商品 ID，且用途为 `VOUCHER_COVER` 或 `VOUCHER_DETAIL` 的媒体。
- 媒体不存在、归属不符、用途不符或已删除统一返回 `404/VOUCHER_MEDIA_NOT_FOUND`，不泄露媒体是否属于其他业务。
- 成功响应保留权威 MIME 类型、UTF-8 内联文件名、准确长度和一小时公开缓存；对象存储不可用返回 `503/OBJECT_STORAGE_UNAVAILABLE`。

## 服务与安全边界

product 只读取自有 `voucher_product.review_status`。platform 只读取自有 `business_media_asset` 并在数据库事务外读取私有S3对象；product不持有platform数据库或对象存储凭据。

内部路径固定为 `GET /internal/v1/business-media/voucher-products/{productId}/media/{mediaId}/content`。调用身份只含 `platform.media.product-read`，请求签名绑定精确路径、请求ID和追踪上下文；禁止查询串、正文、外部Bearer、`TX_XID`和幂等头，失败不重试。Gateway继续拒绝全部 `/internal/**`。

product媒体客户端连接超时为2秒、读取超时为12秒，高于platform S3客户端10秒的单次调用总超时。这样对象存储故障先由platform收敛为`503/OBJECT_STORAGE_UNAVAILABLE`，再由product保持原错误码返回；若platform整体不可达，product仍按失败关闭返回`503/PRODUCT_MEDIA_SERVICE_UNAVAILABLE`。

## 本地验证

- infrastructure：32项，7项环境测试按设计跳过。
- clients：27项全部通过，新增真实HTTP签名GET、二进制与响应元数据验证。
- platform：73项，18项环境测试按设计跳过；新增券媒体绑定归属、用途和专用范围测试。
- product：16项全部通过；新增审核状态、下架/售罄兼容、下游错误映射和公开响应头测试。
- 超时层级：VM首次故障注入发现5秒Feign读取超时会先于platform对象存储10秒总超时触发；专用只读客户端调整为12秒后，错误码透传已在VM复验通过。
- 无DDL、Flyway、依赖版本或消息语义变化。

## 虚拟机验证

提交`33c1a87`完成12组检查：实际MySQL与SeaweedFS字节、MIME/长度/内联文件名/一小时公开缓存、审核状态、媒体归属与用途、无效ID、专用签名范围、跨范围拒绝、Gateway内部路径404、双服务OpenAPI均通过。暂停platform时product明确失败关闭并在恢复后成功；暂停SeaweedFS时platform在10秒内返回`OBJECT_STORAGE_UNAVAILABLE`，product 12秒读取超时允许原错误码透传，恢复后重新读取成功。

商品、媒体和对象夹具均已清理。上一platform/product版本回滚确认新路由不存在，当前版本恢复后镜像身份、健康、只读根、无服务主机端口和唯一Gateway 18080均通过。证据见`docs/verification/product-media.json`、`docs/openapi/product-deployed.json`与`docs/openapi/platform-deployed.json`。
