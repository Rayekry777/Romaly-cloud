# Finance 对齐记录

## 运行基线（已实现）

`roamly-finance`是`payment_transaction`、退款、资金账本和结算事实的唯一写入服务。当前切片只建立可运行边界：Java 21、Spring Boot 4.0.8、Nacos、Seata 2.5.0客户端、MyBatis-Plus、独立MySQL/Flyway、Actuator、Prometheus、OpenTelemetry和Knife4j/OpenAPI。

数据源只允许使用`roamly_finance`和同名账号。应用只加载finance迁移目录，V1包含9张资金业务表，V2包含`undo_log`、`event_outbox`、`event_consumption`和`command_deduplication`。禁止读取trade订单表、product商品表或共享Mapper、Entity和数据库凭据。

当前没有支付、退款、账本或结算业务端点，OpenAPI业务路径为空。Seata配置默认关闭，后续支付确认内部命令接入时才由测试部署显式启用；外部渠道调用仍必须在全局事务之外。

提交`8680cef`完成11项VM验收：应用健康、实际空业务OpenAPI、Knife4j、无支付命令、Gateway内部路径拒绝、独立表集、Flyway V1/V2、finance账号跨库拒绝、Nacos单实例、首次停机回滚和当前恢复、只读根/受限日志/唯一Gateway端口。9张业务表均为空，最终镜像为`sha256:2bead72594681219f0435e266e837745c303bec48426e4362b3ba288942ef70d`。运行基线标记“已实现”；finance整体仍因所有资金业务端点未迁移而保持“开发中”。

## 下一步

下一切片增加只允许trade调用的支付事实与`PAYMENT_FROZEN`幂等命令，再由trade在同一Seata事务内推进订单、发券并调用product确认销量。支付成功公开响应只能在finance、trade和product全部提交后返回。
