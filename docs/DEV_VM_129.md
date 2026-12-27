# Roamly 微服务开发机部署与验收

适用于 Ubuntu 新机 `192.168.126.129`，CPU 8 核、内存 16 GiB。部署目录为 `~/roamly-cloud`。该主机的 MySQL、Redis、消息、文件与注册中心均在本机独立运行。旧机 `.200` 继续用于单体及 RAG。

## 访问与运维

- [网关文档](http://192.168.126.129:18080/doc.html) 和 [城市接口](http://192.168.126.129:18080/api/v1/cities) 可从开发电脑访问。应用栈只对外映射网关的 18080 端口。HTTP 仅用于受信任的开发网段。
- 用户小程序开发版连接新机网关，体验和正式版保持原配置。开发者工具使用本机到 VMware 网络的路由，手机需要另行确认可达性。
- 登录新机后运行以下命令。管理脚本的 start 和 stop 只操作已创建的容器，按依赖顺序启动，反向停止。容器重启策略为 unless-stopped。

```bash
cd ~/roamly-cloud
./roamlyctl status
./roamlyctl check
```

需要主动停机时执行 `./roamlyctl stop`，恢复时执行 `./roamlyctl start`，再做一次 check。四份 Compose 文件共用 roamly-cloud 项目，分别为 core/compose.yaml、middleware.yaml、apps.yaml、monitor.yaml。单独操作时不要清理其他文件管理的容器或删除数据卷。凭据位于受限的服务器目录中，请勿复制到 Git。Alloy 通过挂载 Docker 套接字收集日志，能访问 Docker API，限制对该容器和配置文件的管理权限。

## 初次验收

- MySQL、Redis、RocketMQ 名称服务和 Broker、Nacos、Seata、XXL-JOB、SeaweedFS 共 8 个基础容器。网关、9 个领域服务及语音助手共 11 个 Java 容器。19 个均通过 Docker 健康检查。
- 9 个业务库共执行 43 条 Flyway 迁移，无失败。8 个执行器注册，20 个定时任务启用。仅统计实际触发的任务，低频任务仍须按执行时间观察。
- Prometheus、Alertmanager、Loki、Tempo、Alloy、Grafana 的就绪或健康接口全部返回 200。Prometheus 的 13 个抓取目标均在线。Grafana 已加载 roamly-runtime-overview 仪表盘，日志、指标和链路三个数据源健康检查均通过。合计 25 个容器运行中。
- 初始样本含 126 个套餐、240 条评价、60 篇帖子、52 笔测试订单。西安、杭州、西宁各 19 家门店，每城 36 个在售套餐。已按门店验证定位归属、四种排序、评价接口、套餐详情与列表金额一致性。经网关校验了 279 处图片引用的 SHA-256，包含门店、套餐、帖子和评价。
- 登录、订单查询、语音助手文本会话、登出通过。附近找店返回 6 张卡片，指定套餐返回 1 张卡片。未提交真实订单。未配置外部模型和语音密钥，未验证录音识别、语音合成或微信真机。
- 语音客户端补齐请求编号和 traceparent，语音服务单独设置 `SPRING_CLOUD_OPENFEIGN_MICROMETER_ENABLED=false`，避免自动注入追踪头覆盖签名上下文。保留服务鉴权、HTTP 指标和手动传递的追踪头。重新启用该选项前应复测身份校验和跨服务查询。语音模块 11 项针对性测试通过。
- 运行库的 MySQL 逻辑备份在 `backups/dev-first-20261227_170306.sql.gz`，包含 9 个业务库和 Seata、XXL-JOB，已校验压缩文件并生成同名 .sha256。备份在同一虚拟机，不包含对象存储、Redis 或系统盘，不代替异机备份。导入前的空库结构另存于 `backups/empty-migrated.sql.gz`。

## AI 语音助手运行范围

当前启用文字会话和交易提议，未配置外部模型凭据或开启音频。按[助手联调指南](VOICE_ASSISTANT.md)排查登录、查询和确认卡，按[配置清单](CONFIGURATION.md#roamly-voice)核对开关所属进程。首次验收记录中的测试账号仅用于开发环境。微服务端的完整点击提交、取消以及真机录音与播报需单独验证。

## 用户小程序联调

微信开发者工具中已验证西安首页、动态详情、门店列表、门店与评价、96 元套餐、密码登录、订单列表和详情，以及助手文本查价和购买预览。开发版会话和待清理图片队列独立存储。小程序类型检查、脚本和样式检查及 173 个测试通过。

- 首页原先请求 9 条成功，10 和 20 条返回 503。内容服务现按 PostMediaQuery 的 9 项上限分批读取，按原始关联顺序组装。重新部署后 9、10、20 条均返回 200，内容服务的 PostFeedServiceTest 共 12 项通过。
- 交易库使用 TIMESTAMP，MySQL 默认会话采用 UTC，交易服务 JDBC 使用 Asia/Shanghai，导致确认卡返回的有效期提前 8 小时。开发机 apps129.py 中为交易服务配置了 SPRING_DATASOURCE_URL，追加 `sessionVariables=time_zone=%27%2B08:00%27`，仅将该服务的连接会话设为 UTC+8。重建开发机时需要保留该设置或等效时区配置。
- 重测卡片生成约两秒后剩余 118 秒。输入“算了”后提议撤回。3 次测试提议均为 SUPERSEDED，订单总数仍是 52。没有点击确认下单或执行付款。
- 交易服务重建时 4 个调度任务共 79 次触发失败。交易提交投递、延时投递、审计投递和订单过期检查在恢复后均已再次成功执行。历史失败记录保留。

## 虚拟磁盘与地址

新机已完成扩容。磁盘 /dev/sda 和根分区 /dev/sda2 都为 150 GiB。验收时 ext4 可用容量为 106 GiB，文件系统总容量为 148 GiB。扩容前已在新机 backups 目录保存分区表。

新机 ens33 通过 DHCP 获取 .129，网关绑定该地址。建议在 DHCP 服务中预留该地址。克隆时继承的 Keepalived 曾接管旧机的 .200，现已在新机停止并禁用。复查确认 ens33 仅持有 .129，旧机可继续使用 .200。重启后可用以下命令核对。

```bash
ip -4 -br addr show ens33
df -hT /
systemctl is-active keepalived
systemctl is-enabled keepalived
~/roamly-cloud/roamlyctl check
```

预期 Keepalived 分别显示 inactive 和 disabled。扩容后从微信开发者工具再次请求西安推荐动态，网关返回 HTTP 200 和 10 条记录。
