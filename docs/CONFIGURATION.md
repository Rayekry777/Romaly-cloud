# 配置参考

## 配置来源与加载关系

真实值由受限环境文件或进程环境注入，application.yml定义共同结构，实际存在的application-<profile>.yml覆盖差异。Spring Boot和IDEA不会自动读取任意.env文件；Compose的--env-file用于模型插值，服务env_file才把变量注入容器，两者用途不同。

- Compose内连接使用mysql、redis、nacos、rocketmq-nameserver等服务名；本地IDEA连接隧道127.0.0.1地址与本地端口。
- identity默认dev且有dev/prod文件；Gateway与platform有prod文件；其他业务模块主要为公共配置+discovery。不能假设所有服务都有完整prod配置。
- discovery启用Nacos，namespace=roamly-dev、业务group=ROAMLY；Seata使用SEATA_GROUP。当前键名与固定数据库名不能在手册中随意更名。
- Gateway业务8080，管理端口通常9090；只有Gateway发布宿主机18080，执行器/观测/管理端口均内网。
- 服务功能是否启用以最终绑定配置为准，依赖JAR存在不能证明对应集成已开启。

## 核心配置分组

| 分组 | 关键变量 | 使用与约束 |
|---|---|---|
| 数据库 | DB_HOST、DB_PORT、各服务*_DB_PASSWORD | 库名/用户名已在各服务YAML固定；每库最小权限 |
| Redis | REDIS_HOST、REDIS_PORT、REDIS_PASSWORD | identity DB0、merchant DB1、platform DB2、trade DB3、Gateway DB4，以实际YAML为准 |
| 服务发现 | SPRING_PROFILES_ACTIVE、NACOS_SERVER_ADDR、NACOS_USERNAME、NACOS_PASSWORD | discovery接入，不能混用Nacos管理用户与服务注册用户 |
| 内部调用 | INTERNAL_PRIVATE_KEY、INTERNAL_TRUSTED_KEYS_JSON及各能力RAY_INTERNAL_* | 调用私钥与接收公钥scope配对，默认unconfigured不是可用凭据 |
| 网关 | GATEWAY_FORWARDING_KEY、GATEWAY_CORS_ALLOWED_ORIGINS | 转发签名一致、Origin精确白名单，不设* |
| 限流 | GATEWAY_RATE_LIMIT_ENABLED及速率/容量 | 当前业务20/40，Redis故障503，不允许失败放行 |
| 文档 | GATEWAY_DOCS_ENABLED | 测试显式启用，生产关闭；各服务文档策略另核对 |
| MQ | 各服务RAY_*ROCKETMQ*及审计transport | 至少一次、独立生产/消费ACL，不能只提供NameServer即视为接入 |
| Seata | SEATA_ENABLED、Nacos注册配置 | 短AT数据库事务，TC不可用不降级伪成功 |
| S3 | S3_ENABLED、S3_ENDPOINT/REGION/BUCKET/ACCESS_KEY/SECRET_KEY | 私有桶、最小对象凭据；不能开放匿名桶 |
| 调度 | XXL_JOB_ENABLED、ADMIN_ADDRESSES、ACCESS_TOKEN、EXECUTOR_* | 任务存在且启用；本地兼容调度互斥 |
| 渠道 | RAY_PAYMENT_MODE、RAY_REFUND_MOCK_OUTCOME、RAY_SETTLEMENT_MOCK_OUTCOME | 当前Mock测试，异常outcome只用于受控演练 |
| 租约 | RAY_REFUND_LEASE_SECONDS、RAY_SETTLEMENT_LEASE_SECONDS | 默认30秒，数据库时钟裁决，配置有源码范围限制 |
| AI 语音助手 | `VOICE_ENABLED`、`VOICE_AUDIO_ENABLED`、`VOICE_ACTIONS_ENABLED` | 前两项由 voice 控制，交易开关以 trade 的设置为准。详见[助手指南](VOICE_ASSISTANT.md) |
| 观测 | OTEL_*、MANAGEMENT_* | 发布Compose还注入OTLP与采样参数，以有效运行配置为准 |

密码、PRIVATE_KEY、SECRET、TOKEN及信任身份配置均不得提交真实值。公钥非私密，但信任scope也是授权配置，修改需审查。不要把默认空字符串当作合法生产配置。

## 应用环境变量清单

以下从当前应用YAML占位符逐项汇总；同变量可绑定多个配置项。表中的默认值是源码默认值，不是推荐生产值。没有默认值表示Spring解析必需；有默认值的功能配置仍可能在启用时强制校验。嵌套占位符表示沿用另一个配置项，完整表达式以链接源码为准。

## roamly-content

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-content/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-content/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-content/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_PROFILE_COUNTS_TRUSTED_KEYS` | {} | 敏感/授权配置 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_CALLER` | roamly-content | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `INTERNAL_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_POST_MEDIA_CALLER` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_POST_MEDIA_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_POST_MEDIA_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_CONTENT_CALLER` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_CONTENT_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_CONTENT_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `CONTENT_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-content/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-content/src/main/resources/application.yml) |

## roamly-discovery

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-discovery/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `DISCOVERY_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `XXL_JOB_ENABLED` | false | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `XXL_JOB_ADMIN_ADDRESSES` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `XXL_JOB_ACCESS_TOKEN` | 空值 | 敏感/授权配置 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_ADDRESS` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_IP` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_PORT` | 9998 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `XXL_JOB_LOG_PATH` | /tmp/xxl-job | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `XXL_JOB_LOG_RETENTION_DAYS` | 30 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_BOOTSTRAP_PAGE_SIZE` | 200 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_EVENTS_ENABLED` | false | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_ROCKETMQ_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_ROCKETMQ_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_SHOP_EVENTS_ENABLED` | false | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_SHOP_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_SHOP_ROCKETMQ_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_SHOP_ROCKETMQ_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_DEAD_LETTER_ROCKETMQ_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_MERCHANT_DISCOVERY_REFERENCE_URL` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_PRODUCT_DISCOVERY_SNAPSHOT_URL` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_MERCHANT_KEY_ID` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_MERCHANT_PRIVATE_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_PRODUCT_KEY_ID` | 空值 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `RAY_DISCOVERY_PRODUCT_PRIVATE_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-discovery/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-discovery/src/main/resources/application.yml) |

## roamly-finance

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `FINANCE_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `SEATA_ENABLED` | false | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `NACOS_SERVER_ADDR` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `NACOS_USERNAME` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `NACOS_PASSWORD` | 空值 | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_REDEMPTION_READ_TRUSTED_KEYS` | {} | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_CALLER` | roamly-finance | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_ADMIN_CALLER` | roamly-finance | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_ADMIN_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_ADMIN_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_CALLER` | roamly-finance | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_REFUND_CALLER` | roamly-finance | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_REFUND_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_REFUND_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_MANAGED_REFUND_CALLER` | roamly-finance | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_MANAGED_REFUND_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_MANAGED_REFUND_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_FINANCE_CALLER` | roamly-finance | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_FINANCE_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_FINANCE_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_INTERNAL_PAYMENT_TRUSTED_KEYS` | {} | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_TRADE_MANAGED_REFUND_URL` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_REFUND_MAX_ATTEMPTS` | 3 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_REFUND_LEASE_SECONDS` | 30 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_REFUND_MOCK_OUTCOME` | SUCCESS | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_REFUND_MOCK_SLOW_ONCE_MILLIS` | 60000 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_SETTLEMENT_LEASE_SECONDS` | 30 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_SETTLEMENT_MOCK_OUTCOME` | SUCCESS | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_SETTLEMENT_MOCK_SLOW_ONCE_MILLIS` | 60000 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_FINANCE_PRODUCER_ENABLED` | false | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_FINANCE_PRODUCER_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_FINANCE_PRODUCER_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_REFUND_CONSUMER_ENABLED` | false | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_REFUND_CONSUMER_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_REFUND_CONSUMER_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_DEAD_LETTER_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_DEAD_LETTER_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `XXL_JOB_ENABLED` | false | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `XXL_JOB_ADMIN_ADDRESSES` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `XXL_JOB_ACCESS_TOKEN` | 空值 | 敏感/授权配置 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_ADDRESS` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_IP` | 空值 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_PORT` | 9995 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `XXL_JOB_LOG_PATH` | /tmp/xxl-job | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `XXL_JOB_LOG_RETENTION_DAYS` | 30 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-finance/src/main/resources/application.yml) |

## roamly-gateway

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-gateway/src/main/resources/application-discovery.yml) |
| `GATEWAY_DOCS_ENABLED` | true | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application-discovery.yml) |
| `GATEWAY_RATE_LIMIT_ENABLED` | true | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `GATEWAY_FORWARDING_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `GATEWAY_CORS_ALLOWED_ORIGINS` | 空值 | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `GATEWAY_RATE_LIMIT_ENABLED` | false | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `GATEWAY_RATE_LIMIT_REPLENISH_RATE` | 20 | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `GATEWAY_RATE_LIMIT_BURST_CAPACITY` | 40 | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `GATEWAY_RATE_LIMIT_REQUESTED_TOKENS` | 1 | 敏感/授权配置 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `GATEWAY_DOCS_ENABLED` | false | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `REDIS_HOST` | redis | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `REDIS_PORT` | 6379 | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `REDIS_PASSWORD` | 空值 | 敏感/授权配置 | [YAML](../roamly-gateway/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-gateway/src/main/resources/application.yml) |

## roamly-identity

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `SMS_MOCK_CODE` | 123456 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application-dev.yml) |
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_AUDIT_TRANSPORT` | http | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `XXL_JOB_ENABLED` | false | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `XXL_JOB_ADMIN_ADDRESSES` | http://xxl-job-admin:8080/xxl-job-admin | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `XXL_JOB_ACCESS_TOKEN` | 空值 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_ADDRESS` | 空值 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_IP` | 空值 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_PORT` | 9998 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_INTERNAL_USER_AVATAR_KEY_ID` | 空值 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_INTERNAL_USER_AVATAR_PRIVATE_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_INTERNAL_PROFILE_COUNTS_KEY_ID` | 空值 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_INTERNAL_PROFILE_COUNTS_PRIVATE_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_INTERNAL_PROFILE_CITY_KEY_ID` | 空值 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_INTERNAL_PROFILE_CITY_PRIVATE_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_INTERNAL_LEARNING_KEY_ID` | 空值 | identity 调用 trade 读取有效消费摘要，限 `trade.learning.read` | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_INTERNAL_LEARNING_PRIVATE_KEY` | 空值 | 对应私钥，仅注入 identity 进程 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `INTERNAL_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `INTERNAL_TRUSTED_KEYS_JSON` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `GATEWAY_FORWARDING_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_NAMESRV_ADDR` | rocketmq-nameserver:9876 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `IDENTITY_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `REDIS_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `REDIS_PORT` | 6379 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `REDIS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-identity/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-identity/src/main/resources/application.yml) |

## roamly-merchant

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_PRODUCT_SHOP_APPLICABILITY_URL` | 空值 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_REALTIME_TRANSPORT` | disabled | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_REALTIME_DELIVERY_DELAY_MS` | 1000 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_MERCHANT_DISCOVERY_EVENTS_ENABLED` | false | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_MERCHANT_DISCOVERY_DELIVERY_DELAY_MS` | 1000 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_MERCHANT_DISCOVERY_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_MERCHANT_DISCOVERY_ROCKETMQ_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_MERCHANT_DISCOVERY_ROCKETMQ_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `XXL_JOB_ENABLED` | false | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `XXL_JOB_ADMIN_ADDRESSES` | http://xxl-job-admin:8080/xxl-job-admin | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `XXL_JOB_ACCESS_TOKEN` | 空值 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_ADDRESS` | 空值 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_IP` | 空值 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_PORT` | 9997 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_REALTIME_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_REALTIME_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_PROFILE_CITY_TRUSTED_KEYS` | {} | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_CALLER` | roamly-merchant | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `INTERNAL_TRUSTED_KEYS_JSON` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_CALLER` | roamly-merchant | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_KEY_ID` | unused | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `INTERNAL_PRIVATE_KEY` | unused | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_REVIEW_MEDIA_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_REVIEW_MEDIA_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_REVIEW_MEDIA_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_MEDIA_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_MEDIA_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_MEDIA_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_AUDIT_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_AUDIT_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_INTERNAL_AUDIT_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `SMS_MODE` | MOCK | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `SMS_MOCK_CODE` | 123456 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `RAY_MERCHANT_INVITATION_HMAC_SECRET` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `GATEWAY_FORWARDING_KEY` | 0000000000000000000000000000000000000000000000000000000000000000 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `MERCHANT_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `REDIS_HOST` | localhost | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `REDIS_PORT` | 6379 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `REDIS_PASSWORD` | 空值 | 敏感/授权配置 | [YAML](../roamly-merchant/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-merchant/src/main/resources/application.yml) |

## roamly-platform

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `PLATFORM_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `REDIS_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `REDIS_PORT` | 6379 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `REDIS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_REALTIME_REDIS_FANOUT_ENABLED` | false | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_REALTIME_REDIS_FANOUT_SECRET` | 空值 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `S3_ENABLED` | false | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `S3_ENDPOINT` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `S3_REGION` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `S3_BUCKET` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `S3_ACCESS_KEY` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `S3_SECRET_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `XXL_JOB_ENABLED` | false | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `XXL_JOB_ADMIN_ADDRESSES` | http://xxl-job-admin:8080/xxl-job-admin | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `XXL_JOB_ACCESS_TOKEN` | 空值 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_ADDRESS` | 空值 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_IP` | 空值 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_PORT` | 9999 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_AUDIT_CONSUMER_ENABLED` | false | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_REALTIME_CONSUMER_ENABLED` | false | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_DEAD_LETTER_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_DEAD_LETTER_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_REALTIME_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_REALTIME_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_INTERNAL_USER_AVATAR_TRUSTED_KEYS` | {} | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `AUDIT_TRUSTED_KEYS_JSON` | {} | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `MEDIA_TRUSTED_KEYS_JSON` | {} | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `INTERNAL_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-platform/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-platform/src/main/resources/application.yml) |

## roamly-product

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-product/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-product/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `XXL_JOB_ENABLED` | false | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `XXL_JOB_ADMIN_ADDRESSES` | 空值 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `XXL_JOB_ACCESS_TOKEN` | 空值 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_ADDRESS` | 空值 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_IP` | 空值 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_PORT` | 9993 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `XXL_JOB_LOG_PATH` | /tmp/xxl-job | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `XXL_JOB_LOG_RETENTION_DAYS` | 30 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_AUDIT_TRANSPORT` | disabled | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_AUDIT_DELIVERY_DELAY_MS` | 1000 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_AUDIT_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_AUDIT_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_TRADE_TRUSTED_KEYS` | {} | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_SHOP_APPLICABILITY_TRUSTED_KEYS` | {} | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_DISCOVERY_TRUSTED_KEYS` | {} | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_CALLER` | roamly-product | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_PRODUCT_CALLER` | roamly-product | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_PRODUCT_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_PRODUCT_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_MEDIA_CALLER` | roamly-product | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_MEDIA_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_MEDIA_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_CALLER` | roamly-product | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_PRODUCT_CALLER` | roamly-product | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_PRODUCT_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `RAY_INTERNAL_TRADE_PRODUCT_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `PRODUCT_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `SEATA_ENABLED` | false | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `NACOS_SERVER_ADDR` | 空值 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `NACOS_USERNAME` | 空值 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `NACOS_PASSWORD` | 空值 | 敏感/授权配置 | [YAML](../roamly-product/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-product/src/main/resources/application.yml) |

## roamly-support

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-support/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-support/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `SUPPORT_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `XXL_JOB_ENABLED` | false | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `XXL_JOB_ADMIN_ADDRESSES` | 空值 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `XXL_JOB_ACCESS_TOKEN` | 空值 | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_ADDRESS` | 空值 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_IP` | 空值 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_PORT` | 9994 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `XXL_JOB_LOG_PATH` | /tmp/xxl-job | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `XXL_JOB_LOG_RETENTION_DAYS` | 30 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_CALLER` | roamly-support | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_ADMIN_IDENTITY_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_ADMIN_IDENTITY_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_ADMIN_IDENTITY_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_TRADE_CONTEXT_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_TRADE_CONTEXT_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_TRADE_CONTEXT_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_REFUND_CONTEXT_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_REFUND_CONTEXT_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_REFUND_CONTEXT_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_MEDIA_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_MEDIA_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_SUPPORT_MEDIA_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_AUDIT_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_AUDIT_KEY_ID` | unconfigured | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_INTERNAL_AUDIT_PRIVATE_KEY` | unconfigured | 敏感/授权配置 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_AUDIT_TRANSPORT` | disabled | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `RAY_AUDIT_DELIVERY_DELAY_MS` | 1000 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-support/src/main/resources/application.yml) |

## roamly-trade

| 变量 | 源码默认/必填 | 属性 | 声明 |
|---|---|---|---|
| `NACOS_SERVER_ADDR` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application-discovery.yml) |
| `NACOS_USERNAME` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application-discovery.yml) |
| `NACOS_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application-discovery.yml) |
| `SERVER_PORT` | 8080 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_QR_HMAC_SECRET` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_PAYMENT_MODE` | MOCK | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_TRADE_AUDIT_TRANSPORT` | disabled | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_TRADE_AUDIT_ACCESS_KEY` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_TRADE_AUDIT_SECRET_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_ORDER_DELAY_ENABLED` | false | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_NAMESRV_ADDR` | 空值 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_ORDER_DELAY_PRODUCER_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_ORDER_DELAY_PRODUCER_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_ORDER_DELAY_CONSUMER_ACCESS_KEY` | 空值 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_ROCKETMQ_ORDER_DELAY_CONSUMER_SECRET_KEY` | 空值 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `XXL_JOB_ENABLED` | false | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `XXL_JOB_ADMIN_ADDRESSES` | http://xxl-job-admin:8080/xxl-job-admin | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `XXL_JOB_ACCESS_TOKEN` | 空值 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_ADDRESS` | 空值 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_IP` | 空值 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `XXL_JOB_EXECUTOR_PORT` | 9996 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `INTERNAL_TRUSTED_KEYS_JSON` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_CALLER` | roamly-trade | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `INTERNAL_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_CONSUMER_IDENTITY_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_CALLER` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_IDENTITY_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_TRADE_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_TRADE_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_PRODUCT_TRADE_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_TRADE_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_TRADE_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_SHOP_TRADE_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_PAYMENT_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_PAYMENT_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_PAYMENT_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_REDEMPTION_CALLER` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_REDEMPTION_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_REDEMPTION_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_REDEMPTION_READ_CALLER` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_REDEMPTION_READ_KEY_ID` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_FINANCE_REDEMPTION_READ_PRIVATE_KEY` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_CALLER` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_KEY_ID` | 嵌套回退，见源码 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `RAY_INTERNAL_MERCHANT_SESSION_PRIVATE_KEY` | 嵌套回退，见源码 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `SPRING_PROFILES_ACTIVE` | dev | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `DB_HOST` | 无默认，解析必需 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `DB_PORT` | 3306 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `TRADE_DB_PASSWORD` | 无默认，解析必需 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `REDIS_HOST` | localhost | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `REDIS_PORT` | 6379 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `REDIS_PASSWORD` | 空值 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `SEATA_ENABLED` | false | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `NACOS_SERVER_ADDR` | 空值 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `NACOS_USERNAME` | 空值 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `NACOS_PASSWORD` | 空值 | 敏感/授权配置 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `MANAGEMENT_SERVER_PORT` | 9090 | 普通参数 | [YAML](../roamly-trade/src/main/resources/application.yml) |
| `VOICE_ACTIONS_ENABLED` | false | trade 控制助手出卡和提交。须有主角色有效预览、Redis 授权版本与 V8 迁移。关闭时保留回查和撤回 | [YAML](../roamly-trade/src/main/resources/application.yml) |

## roamly-voice

[基础配置](../roamly-voice/src/main/resources/application.yml) 与 [discovery 配置](../roamly-voice/src/main/resources/application-discovery.yml) 分开加载。服务使用 Redis 保存短期会话，无独立 MySQL 数据源。下表中的空值只表示未配置。

| 变量 | 默认值 | 用途 |
|---|---|---|
| `SERVER_PORT` | `8080` | 容器内服务端口，本机运行多个服务时分配不同端口 |
| `REDIS_HOST`、`REDIS_PORT`、`REDIS_PASSWORD` | 主机必填，端口 `6379`，密码默认空 | 读取会话、单次票据、响应和锁，密码按部署环境注入 |
| `NACOS_SERVER_ADDR`、`NACOS_USERNAME`、`NACOS_PASSWORD` | 启用 `discovery` 时必填 | 命名空间 `roamly-dev`，分组 `ROAMLY` |
| `RAY_INTERNAL_KEY_ID`、`RAY_INTERNAL_PRIVATE_KEY` | 空 | voice 调用 identity，限 `identity.consumer.verify`、`identity.memory.read`、`identity.memory.express`、`identity.history.read`、`identity.history.write`。使用 `voice-identity-v3`，升级时先在接收方登记新范围 |
| `VOICE_TRADE_KEY_ID`、`VOICE_TRADE_PRIVATE_KEY` | 空 | 给 trade 的请求单独签名，权限 `trade.voice.propose` |
| `VOICE_ENABLED` | `false` | 开启登录后的会话和文字轮次 |
| `VOICE_AUDIO_ENABLED` | `false` | 新版按 ASR 与 TTS 各自的可用状态协商，旧版须两项可用 |
| `RAY_INTERNAL_AI_KEY_ID`、`RAY_INTERNAL_AI_PRIVATE_KEY` | 空 | 仅向 platform 的 `POST /internal/v1/ai/sync` 发送 `platform.ai.sync` 签名请求，缺失时保持基础查询 |
| `ROAMLY_AI_INSTANCE_ID` | `default` | 与本环境发布清单对齐，多副本时分别配置 |
| `DASHSCOPE_API_KEY` | 空 | 仅由 voice 使用，供 DeepSeek、ASR 和 TTS 调用 |
| `AMAP_WEB_KEY` | 空 | 高德 Web 服务凭据，天气与路线分别授权 |
| `VOICE_DEV_OPEN_METEO_ENABLED` | `false` | 仅供个人非商业开发测试。显式 `true` 且 profile 为 `dev` 或 `dev,discovery` 时用 [Open-Meteo 市中心估算](VOICE_ASSISTANT.md#个人开发环境的三城天气估算)替代高德天气。仍需启用助手及 `getWeather`，不启用路线或其他外呼 |
| `VOICE_VERIFIED_FREE_FEATURES` | 空 | 仅填已核实的 `WEATHER`、`ROUTE`、`ASR`、`TTS`，用逗号分隔。旧 `PLUS`、`FLASH` 授权不启用文本推理 |
| `VOICE_FREE_DAILY_REQUESTS` | `0` | 地图和音频各自的每日请求上限，按 UTC+8 分日计数。非正值禁用 |
| `VOICE_FREE_UNTIL` | 空 | 地图和音频的免费期截止时间，ISO 8601 UTC，末尾用 `Z`。不足 60 秒时停止启用 |
| `ROAMLY_DEEPSEEK_FREE_ONLY`、`ROAMLY_DEEPSEEK_VERIFIED_UNTIL` | 空 | 核对北京业务空间、用完即停与赠额后填写 `deepseek-v4.1-flash-1214` 及 UTC 截止时刻，两角色共用额度 |
| `VOICE_MODEL_ENDPOINT` | 空 | 推荐北京业务空间专属 `https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions`。联调可手工指定 `https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions` 或 `https://trial.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions`。仅精确地址生效，禁止自动切换，详见[临时使用北京兼容入口](VOICE_ASSISTANT.md#临时使用北京兼容入口) |
| `VOICE_ORIGIN` | `https://servicewechat.com` | 允许的音频 WebSocket 来源 |
| `VOICE_DOCS_ENABLED` | `false` | 语音服务 OpenAPI。网关聚合还需启用 `GATEWAY_DOCS_ENABLED` |
| `VOICE_ACTIONS_ENABLED` | `false` | voice 配置也声明了此变量，实际出卡与确认权限由交易进程校验 |

**文本推理与费用**　主、轻角色均使用百炼的 `deepseek-v4.1-flash-1214`。必须先在百炼核对这把 Key 所属账号的免费额度、有效期和用完即停。将 `ROAMLY_DEEPSEEK_FREE_ONLY` 设为精确模型名，`ROAMLY_DEEPSEEK_VERIFIED_UNTIL` 设为 UTC 截止时间。应用校验部署声明，无法读取百炼余额。模型资格过期、密钥缺失、供应商拒绝时回到基础查询并禁用交易。音频和地图仍有各自的资格与请求数限制。

**兼容与停用**　不改写历史快照。`quota.dailyLimit` 为 0 时关闭文本，-1 和原有效正数表示启用，`reserveTokens` 仅用于兼容。管理端只写 0 或 -1。文本停用无需文本凭据，仍启用的音频要独立检查。发布、回滚要求有相应权限的平台管理员核对差异并二次确认。

**用量口径**　`GET /v1/admin/ai/usage` 返回本环境累计和北京时间今日统计。每次外发调用一条，实际 Token 缺失存 NULL，失败与取消单列。旧预留记录不导入。进程内队列最多 4096 条，经策略心跳每批最多 16 条，平台用环境和调用 ID 去重，成功确认后移出队列。统计故障不阻止推理。异常退出可能丢失未同步的记录，统计不能用来对账。`complete` 反映当前实例上报及已入库记录的完整程度。

**配置迁移**　旧 `VOICE_MODEL`、`VOICE_FLASH_MODEL`、`VOICE_ASR_MODEL`、`VOICE_TTS_MODEL`、`VOICE_SPEAKER` 不再参与选择。迁移后通过后台发布[语音助手配置](VOICE_ASSISTANT.md#双角色运行时与发布)，音频支持 `paraformer-realtime-v2` 识别及 `cosyvoice-v2` 的 `longwan_v2` 音色。未发布时保留基础查询。

**免费额度边界**　上述配置只约束应用请求。请求数与供应商按 token、音频时长或调用次数计算的用量不能直接换算。未确认服务商免费期、免费余量和超额停用措施时，保持能力列表为空、日上限为 0。设备端不持有任何供应商凭据。

**服务间调用**　voice 与 trade 的助手授权校验须指向同一 Redis 实例及相同逻辑库。identity 的消费摘要调用单独使用 `RAY_INTERNAL_LEARNING_KEY_ID` 与 `RAY_INTERNAL_LEARNING_PRIVATE_KEY`，trade 给该调用方授权 `trade.learning.read`。在 identity 和 trade 各自的 `INTERNAL_TRUSTED_KEYS_JSON` 中追加对应公钥与最小权限，保留已有调用方。签名、HTTP 追踪头和数据库时区的联调配置见[开发机验收](DEV_VM_129.md)。修改环境变量后需让目标进程加载新环境，单纯重启旧容器不会更新其创建时的变量。

## Compose与服务端配置

[deploy/.env.example](../deploy/.env.example)提供基础值模板，不含全部功能开关，也不是可直接投入生产的完整配置。组件模板的 `${VAR:?}` 风格必需值（实际语法见源文件）包括不可变镜像、外部env_file和ACL/S3配置路径；复制模板后逐组件补齐，使用config --quiet验证，禁止把展开后的完整配置上传日志。

服务端Nacos认证、RocketMQ ACL、SeaweedFS S3 JSON和XXL管理用户配置与应用YAML不同，来源在deploy对应组件及scripts/*_env.py。不要用应用配置生成完整服务端模型的假设覆盖原配置。

## 现有测试环境示例

以下只描述已有环境，用于定位历史脚本；通用手册使用占位符。

| 参数 | 现有值 |
|---|---|
| SSH服务器 | 192.168.126.129 |
| SSH用户 | ub001 |
| 部署目录 | /home/ub001/roamly-cloud |
| Gateway | http://192.168.126.129:18080 |
| 历史脚本SSH密钥 | 用户目录.ssh/roamly_cloud_ed25519 |
| 本地受限状态 | 忽略的.runtime目录 |
| 运行项目 | roamly-cloud |

scripts/remote.py及不少验收脚本硬编码上述目标；新cloud_ops入口通过--host/--user/--root/--key等显式设置。两套入口不共享目标覆盖，不应把cloud_ops参数理解为全局环境替换。

## 修改配置后的应用

修改env_file不会自动改变现有容器；在确认变量与当前版本兼容后，使用本次发布Compose定向up -d --no-deps重建目标应用，等待健康并验证接口。仅docker restart保留旧容器环境。

回滚镜像与回滚配置需成对保留，数据库只做前向迁移。已投入使用的凭据文件不被生成器静默覆盖，值不一致时应明确报错并按密钥轮换流程处理。
