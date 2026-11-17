# 单机备份与独立恢复

阶段22使用`scripts/verify_backup_restore.py`对授权测试VM执行带校验和的当前版本备份，并在独立Compose项目、内部网络和全新命名卷中恢复。工具不覆盖`/home/ub001/roamly-cloud`现有配置，不删除任何卷，不执行`down -v`或全局Docker清理，也不映射恢复服务端口。

备份目录固定为`/home/ub001/roamly-cloud/backups/<UTC>-<GitSHA>`，权限为部署用户独占。内容包括MySQL逻辑备份、Redis显式SAVE后的RDB/AOF完整卷、RocketMQ存储与ACL配置、SeaweedFS对象数据与S3配置、Nacos数据、Grafana数据，以及当前发布清单；`SHA256SUMS`覆盖全部文件。真实凭据仅保留在该受限目录或恢复项目的0600运行文件中，不能进入Git、日志或验证证据。

恢复项目名为`roamly-restore-<UTC>`，网络标记为internal并创建九个新卷。考虑测试VM只有8GiB内存，MySQL/XXL-JOB、Redis、RocketMQ、SeaweedFS、Nacos和Grafana按组顺序启动、验证后停止，恢复容器和卷保留供审计。验收比较九库Flyway与代表性行数、Redis各DB键数量、RocketMQ新建标记消息、SeaweedFS代表数据文件字节，并要求Nacos、XXL-JOB和Grafana从恢复数据成功启动。

执行前应确认当前24个容器健康、根盘至少保留20GiB、只有Gateway发布18080。执行命令：

```powershell
.venv/Scripts/python.exe scripts/verify_backup_restore.py
```

失败时证据仍写入`docs/verification/backup-restore-final.json`。当前生产环境不自动切换到恢复卷；恢复项目只用于隔离验证。真实生产应把校验和备份复制到异机或对象存储，并增加加密、保留周期、双人审批和定期恢复演练。
