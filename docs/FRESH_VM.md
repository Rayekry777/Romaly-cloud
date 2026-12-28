# 在新 Ubuntu 虚拟机复现 Roamly

本页对应当前开发版的离线镜像首装。开发电脑运行管理端和两个小程序，Ubuntu Server 24.04 amd64 运行微服务。建议 8 核、16 GiB、150 GiB 磁盘，软件源和时间同步可用。SSH 使用专用普通用户，主目录为 `/home/<用户名>`，允许 sudo。安装脚本会安装缺失的 Ubuntu 软件包、启用 Docker、将部署用户加入权限接近 root 的 docker 组、安装 Roamly 巡检定时器。仅在受信任的开发机执行。

## 发布一次，多次使用

发布者在**持有锁定镜像与初始化素材**的 Linux 机器上，从本版本 Roamly-cloud 源码根目录运行下列命令。用单独的源码目录，勿覆盖已有运行目录。Python 3.11+ 需要 PyYAML。当前开发机持有这些镜像和初始化素材，已核对 25 个服务的镜像 ID、架构及 286 个文件的 SHA256。也可以从同版发布包的 `assets` 和预先导入的镜像再次制包。

```bash
python3 deploy/roamlyctl plan
python3 deploy/roamlyctl pack --source "$HOME/roamly-cloud/build" --out "$HOME/release-roamly-v1"
```

- `deploy/inventory.json` 定义 2 个数据服务、6 个中间件、11 个应用和 6 个监控组件。清单不包含历史配额实例或其他项目。`images.lock` 是 linux/amd64 的内容 ID。分发时必须带上 `images.tar`，不能单凭这些 ID 在公网拉取。制包使用 docker image save，不重编 Java、不构建镜像。
- `fixtures.lock` 限定 RocketMQ 初始化工具、开发样本 SQL 和图片。制包不读取线上数据库、数据卷或运行凭据。输出目录还包含启动模板、辅助脚本和记录版本与逐文件摘要的 `release.json`。制品仅用于内部开发，勿将样本、镜像或本地配置提交到 Git。
- 将整个版本目录复制到新机的独立目录，确保部署用户可读。通过可信渠道核对 `sha256sum release.json` 与发布者输出一致。保留完整发布包后，新机运行不需要访问原 VM。本版本未提供公共镜像仓库或在空白 VM 上自动编译源码的流程。

## 新机一条命令安装

在版本目录中复制 `deploy/env.example.yaml` 到 `dev.local.yaml`。填写新机实际私网 IPv4、SSH 用户、环境名和网关端口。保持模板的其他字段，sshKey 留空即可使用开发电脑的 OpenSSH 配置。禁止将密码、私钥、AI 或微信凭据填入清单。

```bash
bash deploy/install.sh "$PWD/dev.local.yaml"
```

脚本要求用户目录尚无非托管的 `roamly-cloud`，在准备系统包前检查 IP 和包摘要。已有 Docker 时需配套 Compose 2.30+。Ubuntu 基础包可预装，缺少时需要访问 apt 源。应用仅映射指定 IP 的网关端口，请将 SSH 与网关访问限制在开发网段。若已备齐系统依赖，以下子命令可单独运行。

```bash
python3 deploy/roamlyctl preflight --env dev.local.yaml
python3 deploy/roamlyctl apply --env dev.local.yaml
python3 deploy/roamlyctl verify --env dev.local.yaml
```

单独 apply 不安装系统定时器。预检检查本机身份、资源、项目冲突和包文件。随后按镜像锁导入，生成专用密钥、账号与带环境标签的 Compose，分层等待服务就绪。MySQL 创建九个业务库、Seata 和 XXL-JOB 库，应用自行执行 Flyway。初始化包括 Nacos 命名空间与授权、RocketMQ 消息权限、微信内部签名、对象存储与 237 个样本对象回读、三城 57 家门店、8 个执行器与 20 个任务。开发模式关闭微信外发，AI、地图、微信登录所需的外部凭据另配。监控复用原有六项组件。

部署目录是 `~/roamly-cloud`。首次登录使用受限目录 `credentials/admin-<用户名>` 中对应的随机初始密码，并按提示改密。Nacos、Grafana、XXL-JOB 各自使用 `credentials/nacos-admin`、`credentials/grafana-admin`、`credentials/xxl-admin`。勿将目录、完整 compose config 输出或凭据贴入日志。

同一发布包与环境可原命令重试。初始化标记、内部密钥校验和非空库检查用于防止重复导入。中断后先查失败阶段，保留整个运行目录及卷。若已有未托管资源、内部身份不一致、换版本或换主机，工具拒绝覆盖。不同版本更新前需备份数据库、对象存储及凭据，参见[部署指南](DEPLOYMENT.md)。当前工具未提供跨版本自动回滚。禁止用清卷或清理孤儿容器解决冲突。

## 开发电脑切换

确认本机可以通过 SSH 登录目标并已核对主机指纹，使用相同的环境文件运行下列命令。开发电脑需要 Python 和 PyYAML。

```bash
python Roamly-cloud/deploy/roamlyctl clients --env dev.local.yaml --workspace .
```

命令更新管理端忽略文件 `Roamly-admin-web/.roamly-local.json` 以及两个小程序的 `miniprogram/config/dev-target.ts`，后两者只包含公开开发 URL，换机后不要提交个人地址。重启管理端开发代理，刷新微信开发者工具。体验与正式地址不变。首次生成时默认只采集该环境，重新生成时保留已登记的 mono 配置。若需同时监管原单体依赖，在管理端本地 JSON 增加同级 mono 对象，填写 host、sshUser、sshKey 和空字符串 environment。单体 Java 仍在开发电脑运行。旧机无需运行安装器。

## 采集与验收

新机按 Compose 项目和环境标签双重筛选，统一标签记录服务名、是否必需和分组。Alloy 仅转发项目内匹配环境的日志。巡检服务每 30 秒读取指定项目状态，持续 60 秒异常或五分钟内重启至少三次会向本环境 Alertmanager 刷新短期事件，停止刷新后约 100 秒失效。运行 `systemctl status roamly-cloud-watch.timer` 和 `journalctl -u roamly-cloud-watch.service` 可查巡检。主机关机或 Alertmanager 自身不可达时，本机巡检无法对外报告，开发管理端会单独显示采集失联。旧机未安装新巡检器，仍沿用原监控。

本次仅做轻量检查。执行 `python3 deploy/check-render.py` 会在临时目录生成两次配置、切换网关地址、比对密钥、校验异常判定，并在有 Docker 时执行 compose config，不启动容器。已在现有 Linux 主机隔离目录通过渲染和 Compose 校验。尚未导出完整镜像包或实际执行新机首装、再次安装和故障恢复。真实空机验收须确认 verify 通过、后台 25 个服务与 Nacos 对齐、样本图片可读、重复执行后无重复任务与账号。
