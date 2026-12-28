# 部署指南

首次复现开发环境优先使用[离线发布包与一键安装](FRESH_VM.md)。本页保留手工装配和升级说明。首装工具只管理自身创建的项目，不接管现有开发机。

## 使用方式与当前能力

本手册描述当前项目的通用部署方法。尖括号内容由操作者替换，现有测试机参数仅在[配置参考](CONFIGURATION.md#现有测试环境示例)中列示。本次核对了源码、配置、实际运行清单与Compose渲染；没有在另一台空白主机执行全栈安装。

仓库的历史deploy_*.py服务于迁移切片，不是可按编号重放的全栈安装器。多个脚本读取gateway-verified.json和前序发布清单，不能直接在空机运行。当前组件模板、Dockerfile 和下面的步骤可用于人工首次搭建。离线首装入口为 `deploy/install.sh`，历史脚本无需重放。

## 环境与目录

开发机：JDK21、Maven3.9、Python3、SSH客户端和项目源码。服务器：Linux、Docker Engine和Compose插件、SSH公钥登录、可用磁盘与稳定时间同步。参考现有4vCPU/8GiB环境可分组启动，完整重建和隔离恢复需预留额外内存、磁盘；这不是生产容量建议。

建议目录：

```text
<DEPLOY_ROOT>/
  core/.env                  # 数据库与Redis真实值，0600
  credentials/               # 各能力密钥、ACL、对象存储配置
  releases/<GIT_SHA>/         # 不可变镜像制品、Compose与校验和
  backups/                   # 备份
  <service>-verified.json    # 已验收运行清单
```

服务器以部署账号执行：

```bash
install -d -m 700 <DEPLOY_ROOT>/core <DEPLOY_ROOT>/credentials <DEPLOY_ROOT>/releases <DEPLOY_ROOT>/backups
docker version
docker compose version
df -h <DEPLOY_ROOT>
free -m
```

预期命令成功且目录归部署账号。Docker权限、空间不足或时间异常先处理，禁止通过清卷继续。

开发机先通过可信渠道核对SSH主机指纹，将公钥配置到目标用户并测试登录：

```bash
ssh -i <SSH_KEY_PATH> <SSH_USER>@<SERVER_HOST>
```

新通用运维入口显式传目标；历史scripts/remote.py仍绑定测试机，不会读取cloud_ops的参数。不要假设修改命令行参数已改变所有旧脚本目标。

## 首次搭建：准备镜像与配置

在开发机仓库根目录：

```powershell
mvn -B --no-transfer-progress test package
javac --release 21 -d .runtime deploy/Healthcheck.java
```

每个应用构建上下文包含目标模块的Spring Boot JAR（命名application.jar）、deploy/Dockerfile.runtime和Healthcheck.class。在对应上下文执行：

```bash
docker build --label org.opencontainers.image.revision=<GIT_SHA> -t roamly-<SERVICE>:<GIT_SHA> .
docker image inspect roamly-<SERVICE>:<GIT_SHA> --format '{{.Id}}'
docker save --output roamly-<SERVICE>-<GIT_SHA>.tar roamly-<SERVICE>:<GIT_SHA>
sha256sum roamly-<SERVICE>-<GIT_SHA>.tar
```

将tar及SHA-256清单传到服务器后，先核验再docker load。标签帮助识别版本，Compose最终引用完整image ID或仓库digest。共享模块JAR必须与本次SHA构建一致，不复用早期target产物。

数据库/Redis镜像摘要见deploy/compose.core.yaml。其他组件使用以下现有构建输入；先准备Dockerfile要求的发行制品，不把宿主机已存在的镜像名当作新机必然可用。

| 组件 | 输入与配置 | 初始化要求 |
|---|---|---|
| Nacos | deploy/nacos/Dockerfile、官方3.1.1发行JAR与配置、编译NacosHealthcheck | 独立认证秘密；roamly-dev命名空间、ROAMLY业务组、Seata组及最小注册用户 |
| RocketMQ | deploy/rocketmq/Dockerfile、start.sh、broker.conf、官方5.3.1发行包 | 校验发行包SHA512；独立管理员/生产/消费账号与Topic/Group ACL |
| Seata | deploy/seata/Dockerfile、application.yml、mysql-connector-j.jar | 独立roamly_seata库/账号，mysql.sql与lock-key-compatibility.sql |
| SeaweedFS | deploy/seaweedfs/compose.yaml，固定版本4.47镜像digest | 私有桶roamly-business，S3身份JSON和访问凭据 |
| XXL-JOB | deploy/xxl-job/Dockerfile、编译XxlJobHealthcheck | 独立roamly_xxl_job库及官方tables_xxl_job.sql，替换默认管理员凭据 |
| 观测 | deploy/prometheus、grafana、alertmanager、loki、alloy、tempo配置 | 为各组件数据目录分配独立卷与正确UID，预置内网数据源 |

所需镜像必须先在服务器可用。仅服务器有镜像ID的离线制品不能跨机器直接引用原ID而跳过load。

### 配置生成与身份配对

从deploy/.env.example复制到受限位置，填写真实随机值；模板不是完整环境开关集合，逐服务完整变量见[配置参考](CONFIGURATION.md)。服务端路径使用绝对路径，环境文件权限0600，父目录0700；不要覆盖已经投入使用的配置。

身份矩阵从现有scripts/*_env.py与客户端/接收方配置读取：生成调用方私钥及接收方公钥scope，分别写入双方服务env_file。生成函数为scripts/service_identity_keys.py中的generate；不能把它的返回值直接打印到构建日志。按能力创建，不允许用万能验证密钥替代。

另外配对Gateway forwarding key、平台Redis扇出HMAC、二维码HMAC、员工邀请HMAC、Nacos用户、RocketMQ各角色与消费组、S3身份、XXL共享token。应用端变量与服务端配置不匹配时必须失败，不能禁用签名或ACL解决。

### 组件Compose装配

deploy/compose.core.yaml仅包含MySQL和Redis，**不能启动完整系统**。首次在服务器存放受限core/.env后：

```bash
docker compose --project-name roamly-cloud --env-file <DEPLOY_ROOT>/core/.env -f <SOURCE_ROOT>/deploy/compose.core.yaml config --quiet
docker compose --project-name roamly-cloud --env-file <DEPLOY_ROOT>/core/.env -f <SOURCE_ROOT>/deploy/compose.core.yaml up -d --wait
```

预期仅MySQL/Redis健康并创建roamly-cloud_default网络，不应公开端口。之后在MySQL内分别为九个库建立同名最小权限账号，每个账号只GRANT自身库.*，不得授予全局权限。部署账号使用交互式密码或受限文件执行SQL，不在命令行写密码。

已有RocketMQ、Seata、SeaweedFS、XXL模板使用该外部网络；先填模板必需的镜像、env_file和安全目录变量，再逐组件执行：

```bash
docker compose --project-name roamly-cloud --env-file <COMPONENT_ENV_FILE> -f <COMPONENT_COMPOSE_FILE> config --quiet
docker compose --project-name roamly-cloud --env-file <COMPONENT_ENV_FILE> -f <COMPONENT_COMPOSE_FILE> up -d --wait
```

Nacos与观测组件的Compose模型当前位于对应deploy_*.py中：按其服务定义准备本次发布Compose，替换镜像和配置路径，保留非root、只读根、tmpfs、数据卷与网络约束；不要直接执行脚本中附带的历史故障验收。该人工装配部分尚未自动化，实际启用前逐项渲染并核对。

## 首次启动与初始化顺序

| 顺序 | 操作 | 成功检查与失败处理 |
|---|---|---|
| 1 | MySQL、Redis，九库九账号和系统库 | SQL连接、账号仅自身库；认证失败先修配置 |
| 2 | Nacos与服务发现配置 | 认证、命名空间与业务注册权限可用 |
| 3 | RocketMQ、ACL、Topic/Group | 授权发送/消费可用，匿名/跨Topic拒绝 |
| 4 | Seata、SeaweedFS、XXL-JOB | 独立系统库、S3私有读写和调度认证可用 |
| 5 | identity、merchant、platform、content、product、trade、finance、support、discovery | 本域Flyway按序迁移、健康、Nacos注册和内部身份互通 |
| 6 | roamly-voice | 准备 Redis、Nacos、到 identity、platform 和 trade 的独立签名，检查服务注册。该服务不创建业务库 |
| 7 | Gateway | 仅18080公开、精确路由、CORS与文档策略正确 |
| 8 | 任务注册与观测 | 启用20个已有处理器，串行有界；Prometheus抓取、Grafana数据源和日志Trace可见 |
| 9 | 管理员与演示链路 | 登录、商户审核、商品、Mock交易可按公开API完成 |

**助手发布顺序**　先登记内部签名范围，依次升级 platform V10、identity V5、product V3 和 trade V8。trade V7 创建确认卡，V8 新增助手授权版本。保持 `VOICE_ACTIONS_ENABLED=false`。再发布 voice 和网关，确认 `/api/v1/voice/sessions` 可用且内部提议接口未对外开放。启用真实推理前核验百炼免费资格、用完即停和实例回执。平台 V9 记录本环境调用用量，V10 保存告警与已读状态。用逐店推荐检查首卡在结束事件前到达，详见[开发机联调](DEV_VM_129.md#2026-12-27-真实模型流式联调)。音频需额外验证 WSS 升级和票据。交易开关最后在 trade 上启用，使用测试账号核对卡片的 120 秒有效期和撤回。配置或回退见[助手指南](VOICE_ASSISTANT.md)。

应用可从不同发布Compose启动，但须使用同项目同网络、唯一服务名。数据库结构由各自应用Flyway执行，不能把单体schema-init.sql灌入各库。先关闭尚未配置好的任务与消费者，连通依赖后显式启用；启用XXL后保持本地调度互斥。

XXL执行器地址为容器可达地址，处理器名称从源码@XxlJob提取，CRON从当前scripts/*xxl_job.py与各任务注册函数核对，不使用宿主机随机IP。任务最终处于启用状态才算完整链路可用；不能以只启动Admin替代任务接入。

### 首个管理员

identity没有匿名“创建超级管理员”接口。首次需要由受控数据库初始化写入一条admin_user：唯一小写username、BCrypt摘要、display_name、role=PLATFORM_ADMIN、status=ACTIVE、force_password_change=1，created_by为空。密码摘要使用项目同一BCrypt实现（gensalt(10)），不把明文放入SQL或Git。第二次初始化先按username检查，已有账号不重置密码、不覆盖权限。

使用只获identity库权限的受控数据库客户端连接roamly_identity，先执行查询；如果已有账号则跳过INSERT。将占位值替换为本环境确定的用户名、显示名和BCrypt摘要，执行结果应为1条新账号或0条已有账号，不回显摘要：

```sql
SELECT id, username, role, status FROM admin_user WHERE username = '<ADMIN_USERNAME>';
INSERT INTO admin_user
  (username, password_hash, display_name, role, status, force_password_change, created_by)
SELECT '<ADMIN_USERNAME>', '<BCRYPT_HASH>', '<DISPLAY_NAME>',
       'PLATFORM_ADMIN', 'ACTIVE', 1, NULL
WHERE NOT EXISTS (SELECT 1 FROM admin_user WHERE username = '<ADMIN_USERNAME>');
```

这段初始化只由受控操作者执行，不配置成每次应用启动自动运行。多操作者同时初始化仍受username唯一约束保护，冲突后查询已有行，不重置账号。

通过POST /api/v1/admin/auth/login登录后，立即PUT /api/v1/admin/auth/password修改初始密码，再使用管理能力创建其他管理员。该步骤属于人工首次引导，不存在可直接运行的匿名bootstrap接口。

### 演示链路

演示数据不放Flyway，不使用历史verify脚本自动种交易夹具。测试环境首次搭建按以下显式流程初始化，并将返回ID和幂等键保存在忽略的.runtime/demo-state.json；重跑前先查询这些ID，创建成功的步骤跳过，交易步骤复用原键。

1. 从运行OpenAPI获取注册、入驻与商品DTO，使用专用演示手机号/账号注册消费者和商户。
2. 商户提交入驻与所需私有材料，管理员审核通过，记录applicationId和shopId。
3. 创建四类演示商品，填完整规则，提交并审核；库存、补贴和售卖状态满足原业务校验。
4. 消费者下单，记录orderId、Idempotency-Key，使用Mock支付发券；商户预览并确认核销，记录券与核销ID。
5. 另建独立订单演示退款，避免对同券同时执行退款和核销；结算按原T+1时间范围执行，不修改历史批次凑展示数据。
6. 按需创建社区内容和客服工单。演示只使用虚构资料和项目支持的Mock渠道。

幂等键并不适用于所有注册/资料接口；无幂等创建接口先按已有账号登录或查询资源，不能盲目重发。此流程是手动操作指南，仓库未提供可无人值守导入整条演示链路的命令。

## 已有环境更新

已有环境以每个<service>-verified.json记录的gitSha、imageId和release为准。先记录当前与上一已验证版本、核对目标源码与数据结构兼容，再从提交SHA构建完整目标JAR、上传校验制品、构建镜像并定向更新。

在发布目录执行以下通用命令，<RELEASE_COMPOSE>必须已写入新image ID和本环境配置路径：

```bash
docker compose --project-name roamly-cloud --env-file <DEPLOY_ROOT>/core/.env -f <RELEASE_COMPOSE> config --quiet
docker compose --project-name roamly-cloud --env-file <DEPLOY_ROOT>/core/.env -f <RELEASE_COMPOSE> up -d --no-deps --wait --wait-timeout 240 <SERVICE>
```

健康后检查实际接口、当前Nacos实例、日志与私有端口，最后原子保存新发布清单。失败恢复上一已验证兼容镜像，细节见[回滚手册](BACKUP_RESTORE.md)。重启现有容器不会加载新镜像或新环境变量。

历史脚本只能在核对目标、依赖与故障注入内容后定向使用，不为了更新一次商品服务重跑从开发初期到最终的全部脚本。

## 验收与验证程度

开发机检查网关：

```bash
curl --fail http://<SERVER_HOST>:18080/api/v1/cities
curl --fail http://<SERVER_HOST>:18080/v3/api-docs
curl -i http://<SERVER_HOST>:18080/internal/v1/users/1
```

测试文档启用时前两项200，内部路径404；文档关闭时按配置验收。再完成三登录域和一条实际Mock交易链。核对服务健康、迁移版本、权限、仅Gateway端口及原eventId恢复。

本次文档整理实际验证为：源配置检查、现有环境读取、发布Compose渲染、通用运维入口测试；未执行首次安装、演示业务写入或故障演练。不以历史机器证据替代新机器验收。
