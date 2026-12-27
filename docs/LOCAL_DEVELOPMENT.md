# 本地开发

## 环境与构建

在仓库根目录准备JDK21、Maven3.9和Python3；使用项目现有依赖，不把文档整理当作升级机会。

```powershell
java -version
mvn -version
python --version
python -m venv .venv
.venv/Scripts/python.exe -m pip install -r scripts/requirements.txt
mvn -B --no-transfer-progress test
.venv/Scripts/python.exe -m unittest discover -s scripts -p "test_*.py"
.venv/Scripts/python.exe scripts/verify_service_boundaries.py
.venv/Scripts/python.exe scripts/verify_java_layout.py
```

期望Java与Maven使用同一JDK21。Linux/macOS虚拟环境路径为.venv/bin/python。数据库环境条件未提供时，部分Java集成测试会跳过；构建通过不能替代外部集成验证。

修改单个模块可运行：

```powershell
mvn -B --no-transfer-progress -pl roamly-product -am test compile
mvn -B --no-transfer-progress -pl roamly-product -am dependency:tree
```

`-am`构建所需公共模块，不会启动整套业务。只有需要镜像时才package。

## IDEA Run/Debug

1. 以根pom.xml导入Maven聚合工程，Project SDK与Maven Runner均选择21。
2. 为每个 Spring Boot 入口单独配置运行参数。完整环境有 Gateway、九个持有业务库的服务和 `roamly-voice`，共 11 个应用。
3. 在运行配置设置目标服务实际必需环境变量，来源为[配置参考](CONFIGURATION.md)；IDEA不会默认自动加载.env文件。
4. 独立调试时可保持Nacos关闭，并设置该模块已有的内部客户端URL配置；需要跨服务调用时先准备签名私钥、接收方公钥scope与对应依赖。
5. 使用discovery Profile时提供Nacos地址、用户和密码；命名空间roamly-dev、组ROAMLY是当前源码约定。
6. 本地实例注册到远端Nacos必须公布远端容器可达的开发机地址，不能公布127.0.0.1；不要让本地调试实例接管共享环境的真实任务或消费组。

临时调试关闭XXL与MQ消费者时，会失去对应异步能力；不要把“HTTP进程启动”当作完整业务链路可用。

## 包结构与重命名

IDEA在每个模块的`src/main/java`下只需查看`com.roamly.<服务名>`。Controller、Service、数据访问、权限、事件和任务分别归类，测试按主要被测类同步分包；共享模块按领域或基础设施职责组织，见[源码目录](../README.md#源码目录)。

使用IDEA的Refactor → Move／Rename移动Java类，随后运行`verify_java_layout.py`和受影响模块测试。结构检查会验证包名与目录、根包混放、角色目录、旧包引用、扫描边界和测试读取的源码路径。`ray.*`、`RAY_*`仍是现有配置协议，不能随Java包名一起替换；表名、事件名、Topic和接口路径也保持原契约。

如果旧检出在移动类后报重复Bean或加载旧类，先停止本地相关进程，核对错误中完整类名与`target/classes`、`target/test-classes`。只移走已经没有对应源码的旧类及其内部类，保留备份，再重新编译；不要清理数据库或远程容器。新检出的空构建目录没有这类残留。历史OpenAPI、验证JSON与针对旧SHA的探针保留当时类名，不用于判断当前源码分包。

## SSH隧道

中间件主机端口不公开。开发机先用已验证主机指纹的密钥登录，再转发到服务器Docker网络中的目标地址。

在服务器查询容器IP：

```bash
docker inspect --format '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' roamly-cloud-mysql-1
```

在开发机另开终端，替换尖括号内容：

```bash
ssh -i <SSH_KEY_PATH> -N -L 127.0.0.1:13306:<MYSQL_CONTAINER_IP>:3306 <SSH_USER>@<SERVER_HOST>
```

IDEA配置DB_HOST=127.0.0.1、DB_PORT=13306；服务器容器中的DB_HOST仍应是mysql。Redis类似转发6379，账号密码使用受限配置。容器重建可能换IP，连接拒绝时重新查询并重建隧道。隧道终端关闭即停止转发，不修改Docker端口。

需要连接多种服务时使用多个127.0.0.1绑定隧道。不要通过临时公开MySQL/Redis管理端口解决联调问题。

## 本地调试 AI 助手

用 `com.roamly.voice.VoiceApplication` 启动助手。先配置 Redis、服务发现和访问 identity、platform、trade 的内部签名，再设 `VOICE_ENABLED=true`。默认可以只验证文字查询，不需要麦克风或外部模型。网关通过 `lb://roamly-voice` 寻址。按[部署指南](DEPLOYMENT.md)完成配套迁移，核对 `trade` V8 与确认卡权限，需测试购买预览时再开启交易开关。

从小程序套餐页问“这个套餐多少钱”，先检查 `/api/v1/voice/sessions` 和后续轮次是否返回 200。语音服务的契约可在开启对应文档开关后通过 `/v3/api-docs/voice` 查看，交易确认和回查则查看 `/v3/api-docs/trade`。详见[助手联调指南](VOICE_ASSISTANT.md)。

## 接口联调

启用测试文档后：

```bash
curl --fail http://<SERVER_HOST>:18080/v3/api-docs
curl --fail http://<SERVER_HOST>:18080/v3/api-docs/identity
curl --fail http://<SERVER_HOST>:18080/doc.html
```

期望200；生产配置关闭文档时404是正常行为。Swagger UI不是项目入口。登录按消费者、商户、管理员分别获取opaque Bearer，不混用Token；请求Idempotency-Key按各接口OpenAPI要求提供，Long字段保持字符串。

实际请求Schema以运行文档为准，docs/openapi只用于离线对比。401检查登录域与账号状态，403检查角色/资源，503检查权威依赖、服务发现、签名与超时，不改权限绕过故障。

## 测试与脚本分类

| 类型 | 示例 | 影响 |
|---|---|---|
| 本地测试 | Maven、Python unittest、verify_service_boundaries | 不连接VM或变更业务环境 |
| 通用运维 | cloud_ops preflight/status/config-check | SSH读取现有运行状态 |
| 部署 | deploy_*.py | 构建、更新、迁移、回滚并可能写验证证据 |
| 历史验收 | verify_trade_*、verify_finance_*等 | 可能种夹具、停依赖、修改任务和执行交易 |
| 恢复演练 | verify_backup_restore、verify_gateway_rollback | 暂停组件、生成恢复卷或切换版本 |

没有显式外部授权配置时，不为“跑一遍所有脚本”连接测试VM。已有用户deploy_product_delete.py改动未纳入交付，避免使用它进行部署。
