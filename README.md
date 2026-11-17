# Roamly Cloud

Roamly Cloud 是现有 Roamly 模块化单体的等价微服务实现。本期单虚拟机测试版已承接冻结基线的214/214个公开操作，接口路径、权限、业务状态机、金额口径和业务结果保持一致；支付、退款和结算继续使用Mock渠道。

- 单体行为基线：Roamly仓库提交`61530c8`
- 测试入口：`http://192.168.126.129:18080/api/v1/**`
- 虚拟机：`ub001@192.168.126.129`，目录`/home/ub001/roamly-cloud`
- 运行结构：Gateway加九个业务服务、九个独立MySQL库、独立Redis、Nacos、RocketMQ、Seata、SeaweedFS、XXL-JOB及可观测组件
- 数据边界：51张业务表唯一归属，禁止跨库写、共享Entity/Mapper和跨库Join
- 主机暴露：仅Gateway `18080`，所有中间件与管理端口只在Compose网络内可见

权威文档为[后端开发契约](BACKEND_DEVELOPMENT.md)、[数据库结构与归属](DATABASE_SCHEMA.md)、[214项对齐验收](docs/PARITY_ACCEPTANCE.md)、[运行手册](docs/OPERATIONS_RUNBOOK.md)和[交付进度](docs/DELIVERY_PROGRESS.md)。机器证据集中在`docs/verification`，最终对齐与运维证据分别为`parity-final.json`和`operations-final.json`。

## 技术栈

Java 21、Spring Boot 4.0.8、Spring Cloud 2025.1.3、Spring Cloud Alibaba 2025.1.0.0、MyBatis-Plus 3.5.17、Sa-Token 1.46.0、MySQL 8.4、Redis 7.4、Nacos 3.1.1、RocketMQ 5.3.1、Seata 2.5.0、XXL-JOB 3.4.2、SeaweedFS、OpenTelemetry、Prometheus、Grafana、Loki、Tempo和Alertmanager。

## 开发与验收

本地需要Java 21、Maven 3.9和Python 3，Python依赖见`scripts/requirements.txt`。真实配置只存在于忽略的`.runtime`与VM受限目录，仓库只提交模板。

关键终验入口：

```powershell
.venv/Scripts/python.exe scripts/verify_database_boundaries_final.py
.venv/Scripts/python.exe scripts/verify_flyway_empty_databases.py
.venv/Scripts/python.exe scripts/verify_parity_final.py
.venv/Scripts/python.exe scripts/verify_vm_recovery.py
.venv/Scripts/python.exe scripts/verify_backup_restore.py
.venv/Scripts/python.exe scripts/verify_operations_final.py
```

Java改动必须运行相关模块测试与编译；Controller、DTO和权限变化还需验证实际`/v3/api-docs`、`/doc.html`以及400/401/403/404/409/429/503。Flyway只能追加版本，并完成空库迁移、正式库升级、索引和唯一约束检查。

## 部署、回滚与恢复

应用按已提交Git SHA构建不可变镜像，由对应`scripts/deploy_*.py`执行预检、定向更新、健康等待、实际接口和受限日志检查。远端`<service>-verified.json`是当前运行版本真源。回滚只使用已验证SHA和镜像，不回退Flyway或替换当前数据卷。

当前备份恢复流程见[单机备份与独立恢复](docs/BACKUP_RESTORE.md)：备份带SHA-256校验和，恢复使用独立Compose项目、internal网络和九个新卷，不覆盖当前测试环境。禁止执行`docker compose down -v`、删除业务卷、全局Docker prune、覆盖真实`.env`、输出密钥或公开中间件端口。

本期不阻塞项为TLS/mTLS、多实例服务、多Broker高可用、跨主机灾备、真实金融渠道和生产在线迁移/双写/切换。
