# Roamly Cloud 测试版运行手册

## 部署与健康

授权测试入口为`http://192.168.126.129:18080/api/v1/**`，远端根目录为`/home/ub001/roamly-cloud`。只有Gateway允许发布主机18080；MySQL、Redis、Nacos、RocketMQ、Seata、SeaweedFS、XXL-JOB和可观测组件只在Compose网络内访问。

应用按当前Git SHA构建不可变镜像，并由对应`scripts/deploy_*.py`执行预检、定向更新、健康等待、实际接口和受限日志检查。运行版本以远端`<service>-verified.json`为准，不能仅凭镜像标签判断。任何可运行变更必须先提交，再部署，再把实际证据独立提交。

日常只读检查：

```text
docker compose ls
docker ps --filter label=com.docker.compose.project=roamly-cloud
docker inspect roamly-cloud-gateway-1
```

不得输出容器环境、真实`.env`、Token、消息凭据或S3密钥。日志只读取故障时间窗和必要行数。

## 定向回滚

每个服务保留当前和上一已验证SHA的镜像、Compose片段与发布清单。回滚必须使用对应领域的`verify_*_rollback.py`或部署脚本已有回滚分支，流程为：确认目标SHA仍在本地Git历史且镜像ID匹配发布清单；仅更新目标服务；等待健康；验证公开接口、OpenAPI、数据库前向兼容和端口；再恢复当前SHA并重复验证。禁止回退Flyway、替换数据卷或删除消息存储。

若失败发生在数据库迁移后，应用回滚只能回到能读取当前前向结构的已验证版本。若不存在兼容版本，应保持当前数据库，停止故障服务并修复前向版本，不执行手工降级DDL。

## 故障处理

- Gateway或业务服务异常：核对发布清单、健康、Nacos注册、只读根和最近受限日志；定向回滚单服务。
- MySQL/Redis异常：停止业务写入口，保留卷和容器，禁止初始化空卷；从校验和备份在独立项目验证后再决定切换。
- RocketMQ异常：业务Outbox保持待发，恢复Broker后观察同eventId确认；不能生成新事件替代原事件。
- Seata状态未知：保留Outbox PENDING/UNKNOWN，查询TC最终结果；不得人工推定提交成功。
- 对象存储异常：媒体命令失败关闭，业务元数据不得伪造已绑定；恢复后按原幂等键重试。
- XXL-JOB异常：确认本地`@Scheduled`回退是否互斥，恢复后按原任务参数和幂等键重放。

## 备份恢复与禁止项

当前备份恢复流程见`docs/BACKUP_RESTORE.md`，正常重启门禁见`docs/VM_REBOOT_RECOVERY.md`。禁止`docker compose down -v`、删除业务卷、全局Docker prune、覆盖真实`.env`、公开中间件端口或跨库手工修正业务事实。备份恢复、回滚和故障处理完成后均需再次确认24个当前容器、九个应用健康、唯一18080端口及214项对齐证据不失效。
