# 商品域对齐记录

## 当前状态

阶段 12 为开发中。首个切片实现消费者公开店铺商品列表和商品详情：

- `GET /v1/shops/{shopId}/voucher-products`
- `GET /v1/voucher-products/{productId}`

商品媒体内容、商户商品管理、管理员审核、补贴、库存命令、销量事件和交易可购快照仍未实现，不能据此标记阶段 12 完成。

## 数据与服务边界

product 只读写 `roamly_product` 的七张商品事实表。门店名称、分类、封面、地址、评分和当前状态由 merchant 新增的 `GET /internal/v1/shops/{shopId}/product-snapshot` 返回，product 不持有门店 Mapper、Entity 或数据库凭据。

内部调用使用 product 专用 Ed25519 服务身份、`merchant.shop.product-read` 单一范围、请求 ID 和追踪上下文。客户端仅允许无正文、无查询串、无外部 Bearer、无事务头和无幂等头的精确 GET，且失败不重试。门店权威服务不可用时公开查询返回 503，不使用缓存状态执行公开资格判断。

## 业务对齐

店铺列表保持单体顺序和判定：先确认门店存在，再校验公开接口的 `status` 只能为空或 `ON_SALE`；门店非 `ACTIVE` 时返回空列表。候选商品必须审核通过，并同时满足原销售状态为 `ON_SALE`、库存大于零、已到开售时间且未超过结束时间，最后按商品 ID 升序返回。

详情必须同时满足相同公开资格，否则统一返回 `VOUCHER_PRODUCT_NOT_FOUND`。返回模型保留字符串 ID、分为单位的金额、有效期和使用规则文案、套餐项、详情分段、标签、代金券规则、折扣券规则、次卡规则及门店摘要。四类券型和历史事实没有被重新解释。

商品封面继续生成单体兼容路径 `/v1/voucher-products/{productId}/media/{mediaId}/content`。本切片尚未实现该媒体内容接口，因此部署验收前不会把商品媒体能力标记完成。

## 本地验证

- infrastructure：32 项，7 项环境测试按设计跳过。
- clients：26 项全部通过，其中 2 项为商品门店签名客户端真实 HTTP 测试。
- merchant：145 项全部通过，新增门店商品快照和专用范围门禁测试。
- product：13 项全部通过，覆盖公开路由、字符串 ID、销售资格、门店状态、四类结构化展示事实、错误映射及真实 Spring 构造器装配。
- product 聚合依赖编译通过；未修改 Flyway，仍使用既有 V1/V2。

首次 VM 部署时，product 因业务服务具有两个构造器但运行时构造器未显式标注而未通过就绪检查；部署脚本已自动恢复上一版 merchant 并停止首次 product，未修改或删除数据卷。当前已显式标注运行时注入构造器，并增加独立 Spring 容器装配回归测试。实际 MySQL、Nacos、Gateway、部署 OpenAPI、依赖中断和跨版本回滚仍待修复提交后重新执行，因此本记录当前只代表本地实现完成。
