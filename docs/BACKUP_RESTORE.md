# 备份、恢复与版本回滚

## 先区分三种操作

| 操作 | 用途 | 对当前环境的影响 |
|---|---|---|
| 读取状态/清单 | 日常巡检 | 只读 |
| 应用回滚 | 恢复上一兼容版本 | 替换目标应用容器，断开连接 |
| 全备与隔离恢复演练 | 验证备份可用 | 短暂停部分组件、生成备份与九个新卷 |

镜像回滚不会回退数据库。真实.env、私钥、ACL与对象配置属于备份敏感资料，不进入Git或普通日志。

## 通用备份流程

在服务器维护窗口准备新目录<DEPLOY_ROOT>/backups/<UTC>-<GIT_SHA>，记录当前镜像、发布清单、数据库版本与备份开始结束时间。目录0700，含凭据文件0600。

备份九个业务库及Seata/XXL等系统配置库；MySQL逻辑备份使用single-transaction、routines、events、triggers与hex-blob。只提供单库一致性快照时不能宣称跨所有组件同一时刻一致，严格业务恢复点需先暂停写入和排空任务。

Redis显式SAVE并短暂停机后归档完整RDB/AOF卷，不能仅复制dump.rdb覆盖启用AOF的新实例。RocketMQ受控停止后备份store与ACL，恢复后保留消息身份；SeaweedFS备份对象卷和S3配置。Nacos、XXL及Grafana保留数据与配置，发布清单记录恢复镜像和Compose。

归档完成后在备份目录运行：

```bash
sha256sum <ARCHIVE_FILE> > SHA256SUMS
sha256sum -c SHA256SUMS
```

多个文件应将每个归档的校验行加入同一清单，确认全部OK再复制到受限异机存储。备份文件不等于恢复验证。

## 现有受控演练工具

仓库根目录、已确认历史测试环境及维护窗口后执行：

```powershell
.venv/Scripts/python.exe scripts/verify_backup_restore.py
```

该工具通过scripts/remote.py绑定现有测试机，不接受cloud_ops的目标参数；迁移到其他环境前必须核对内部固定服务名、卷名、路径、凭据来源和测试假设。不能把上面命令直接当作通用新机恢复器。

执行前要求当前24组件就绪、Gateway唯一18080和至少20GiB空闲。工具生成UTC+GitSHA备份目录，短停Redis、RocketMQ和对象/配置组件制作归档；MySQL逻辑快照不主动全局冻结业务写入。用于单机测试恢复演练，不声明金融生产跨组件一致恢复点。

它会创建Redis DB15无过期随机标记和RocketMQ标记消息以检查数据，标记按代码finally清理规则处理；隔离恢复数据与卷保留供审计，不能当作生产业务数据。

## 独立恢复与验收

恢复必须使用独立Compose项目、internal网络和全新数据卷，不覆盖当前真实.env，不替换当前业务卷，不公开恢复端口。按内存容量分组启动并等待健康。

| 数据 | 校验方式 |
|---|---|
| MySQL | 九库与系统库、Flyway版本、表数、代表性业务行数 |
| Redis | 完整RDB/AOF恢复，随机标记值SHA-256一致；各DB键数仅观测，TTL自然过期不要求相等 |
| RocketMQ | 原key标记消息恰好一条，ACL可读和存储恢复 |
| SeaweedFS | 代表性数据文件大小与SHA-256逐字节一致 |
| Nacos/XXL/Grafana | 从恢复配置/数据成功启动 |

这是代表性恢复验证，不等于逐行、逐对象全量内容比对。XXL系统数据随MySQL恢复，Prometheus/Loki/Tempo历史时序数据未纳入现有全备工具，观测静态配置从Git恢复。

工具最终写docs/verification/backup-restore-final.json，成功或失败均记录本轮结果；旧结果仍由Git保留。失败查本轮status/failureType和受限日志，先恢复活动组件；不能因失败删除现有卷。恢复项目最终停止，九个新卷保留，重试会新增恢复资料，需预先规划磁盘。

## 应用版本回滚

已有发布清单保存当前及previousVerified的SHA、imageId和release。先核对目标镜像存在、JAR来源、Compose环境引用，以及新结构对旧应用是否兼容；finance V9以前的Worker不能任意作为回滚目标。

在服务器指定已确认的上一发布Compose：

```bash
docker compose --project-name roamly-cloud --env-file <DEPLOY_ROOT>/core/.env -f <PREVIOUS_RELEASE_COMPOSE> config --quiet
docker compose --project-name roamly-cloud --env-file <DEPLOY_ROOT>/core/.env -f <PREVIOUS_RELEASE_COMPOSE> up -d --no-deps --wait --wait-timeout 240 <SERVICE>
```

随后确认健康、公开接口、权限、数据库版本、端口和发布清单。事故回滚与演练不同：事故回滚验证旧版后保留旧版为当前并更新清单；演练必须在finally恢复原当前版本并复验。

现有Gateway演练：

```powershell
.venv/Scripts/python.exe scripts/verify_gateway_rollback.py
```

它会真实切换上一镜像、验证公共面，并在finally恢复当前镜像及更新证据；不是永久回滚命令，也不适用于任意服务或目标机器。

## 恢复后的检查

用[日常运维](OPERATIONS_RUNBOOK.md)检查容器、唯一入口、Nacos、任务、原eventId重试、权限和代表业务链。Seata/消息结果未知时保持隔离，不推定成功；数据库故障不得重建空卷或通过手工跨库写业务事实“对齐”。

禁止docker compose down -v、删除数据卷、全局Docker清理、覆盖真实.env或降级Flyway。生产还需异机加密、保留策略、恢复点/恢复时长目标与真实渠道对账，本工具尚未提供这些能力。
