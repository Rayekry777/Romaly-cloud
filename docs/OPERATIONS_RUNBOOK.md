# 日常运维与排障

## 配置目标

在开发机仓库根目录的PowerShell中设置可替换参数：

```powershell
$CloudTarget = @("--host", "<SERVER_HOST>", "--user", "<SSH_USER>", "--root", "<DEPLOY_ROOT>", "--key", "<SSH_KEY_PATH>")
.venv/Scripts/python.exe scripts/cloud_ops.py @CloudTarget preflight
.venv/Scripts/python.exe scripts/cloud_ops.py @CloudTarget status
.venv/Scripts/python.exe scripts/cloud_ops.py @CloudTarget config-check
```

非22端口追加--port；其他项目追加--project；自定义指纹文件使用--known-hosts。脚本只使用密钥，要求已验证known_hosts，目标必须显式指定。

preflight读取Docker/Compose、磁盘和内存；status读取项目容器状态；config-check读取十应用发布清单，渲染对应Compose且不输出完整配置。它们不创建容器或变更业务。目录尚未建立时preflight的目录检查失败；首次搭建先按[部署指南](DEPLOYMENT.md)建目录。

## 读取受限日志

```powershell
.venv/Scripts/python.exe scripts/cloud_ops.py @CloudTarget logs trade --since 10 --tail 100
```

只看最近10分钟最多100行，最大60分钟/500行。先按请求ID或traceId缩小范围；应用日志可能仍含业务元数据，不转发未经检查的原始日志。该命令不输出环境文件或docker inspect完整配置。

## 定向启停与重启

以下操作会影响目标应用连接和在途请求，在维护窗口执行：

```powershell
.venv/Scripts/python.exe scripts/cloud_ops.py @CloudTarget restart discovery
.venv/Scripts/python.exe scripts/cloud_ops.py @CloudTarget stop discovery
.venv/Scripts/python.exe scripts/cloud_ops.py @CloudTarget start discovery
.venv/Scripts/python.exe scripts/cloud_ops.py @CloudTarget status
```

生命周期命令允许包括 `voice` 在内的 11 个应用，执行前校验容器的项目与服务标签。基础设施不允许通过该入口停机；restart是重启现有容器，不是发布。命令返回不代表健康等待已完成，需查看status及实际接口，再检查恢复日志。

涉及finance升级先停领取新任务并排空租约/渠道调用，保留现有attempt与渠道键；不能随意重启旧Worker处理新结构。基础设施维护按对应备份恢复流程，禁止换成空卷“修复”。

## 健康与资源检查

服务器终端：

```bash
docker ps --filter label=com.docker.compose.project=roamly-cloud --format '{{.Names}} {{.Status}} {{.Ports}}'
docker stats --no-stream --format '{{.Name}} {{.MemUsage}} {{.CPUPerc}}'
df -h <DEPLOY_ROOT>
```

当前开发机运行 11 个应用、8 个基础组件和 6 个监控组件，共 25 个容器。无healthcheck的组件需额外检查其内部端点，不能只看Running。只有Gateway对外18080；EXPOSE显示8080/tcp不等于发布了宿主机端口。

磁盘升高时先审计release、镜像和卷引用，不直接prune。RocketMQ有磁盘保护，发布与恢复操作需按工具各自阈值预留空间；根盘仍能写入不等于Broker允许发送。

## 管理界面与隧道

Nacos、XXL-JOB、Grafana、Prometheus等只在内网。服务器查询目标容器IP，开发机SSH转发到127.0.0.1；方法见[本地开发](LOCAL_DEVELOPMENT.md#ssh隧道)。Grafana内部3000、XXL内部8080/xxl-job-admin、Prometheus内部9090，实际端口以配置为准。

使用专用管理账号，不输出配置文件和完整容器环境。断开隧道即关闭访问，不增加Compose主机端口。

## 任务运维

通过XXL认证管理端查看执行器注册、最近trigger/handle状态、失败原因与下次执行。确认20个当前业务处理器均有对应启用任务；只触发Admin不等于处理成功。

手动执行沿用原参数，不覆盖任意addressList；先确认处理器幂等、时间窗口与lease条件。开启XXL时，本地业务@Scheduled保持关闭。SSE心跳不属于业务重复调度。

## 常见故障

| 现象 | 先检查 | 恢复原则 |
|---|---|---|
| 助手能查价格却无法出卡 | trade 的 `VOICE_ACTIONS_ENABLED`、身份签名、V7 与 V8 迁移、助手授权版本及交易策略 | 按[助手指南](VOICE_ASSISTANT.md)核对交易权限和目标账号 |
| 助手仅返回基础查询 | 配置回执、可用角色、免费期和供应商返回结果 | 先核对最终 `mode` 和运行用量，检查是否停用文本推理。本地仅统计调用，免费额度和用完即停状态在百炼核实 |
| 文字与卡片在结束时一起出现 | Servlet 刷新、网关 NDJSON 类型和反向代理缓冲 | 逐段记录首条状态、首卡和 `done`，再比对[真实联调](DEV_VM_129.md#2026-12-27-真实模型流式联调) |
| 确认卡立即过期或提交结果不明 | `expiresAt`、JDBC 与 MySQL 会话时区、原 `actionId` | 先回查同一操作，避免重复提交。见[开发机验收](DEV_VM_129.md) |
| 文字正常但无音频 | `audio`、票据有效期、WS 升级头、来源和权限 | 保留文字入口，重连时申请新票据 |
| Gateway 503 | Nacos注册、目标健康、Redis限流存储、内部依赖 | 修复依赖后重试原请求，不改成成功降级 |
| 401/403 | Token登录域、即时禁用、角色、门店/资源归属、签名scope | 修正确认的身份/配置，不放宽权限 |
| Outbox积压 | Broker磁盘、ACL、原eventId、XXL执行结果 | 恢复后原事件补发，不生成替代事件 |
| Seata UNKNOWN | TC终态、Trade提交投递任务和原XID | 未确认保持UNKNOWN，不把Finished当提交 |
| 退款卡住 | attempt租约、当前owner、渠道结果、重试上限 | 原渠道键恢复，人工态受控处理 |
| 发现页滞后 | 消费组、版本时间栅栏、Bootstrap检查点 | 修复来源后按原runId恢复，完整一轮才清缺源 |
| 文件不可读 | 业务权限、元数据、S3与绑定恢复阶段 | 不把私有桶改公开，不伪造绑定 |
| 实时消息缺失 | 会话、门店范围、Redis扇出签名、连接清理 | 重连认证并回查权威接口 |
| 重启后短暂不可达 | 容器IP与JVM DNS缓存、Nacos恢复 | 有界等待与重试，SQL/权限异常不吞掉 |

## 工具边界

cloud_ops支持目标参数；旧deploy/verify脚本仍通过scripts/remote.py和各自常量绑定历史环境。部署、全量对齐和故障演练会写数据或更新证据，均不是日常巡检命令。

用户deploy_product_delete.py未提交修改移除了显式媒体写身份注入，当前保留但排除交付；不要用该工作副本部署。回滚和备份见[专门手册](BACKUP_RESTORE.md)。
