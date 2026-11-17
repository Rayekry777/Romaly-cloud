# Nacos注册与发现子项（已实现）

固定服务端3.1.1，与Alibaba BOM中的Nacos客户端3.1.1对齐。官方Docker镜像拉取超时后，采用官方GitHub release发行包，核对发布资产SHA256 debde7ee40ecc1d88ee21f7aee87df18e3006cde07482fd81f6a6847f0375442；没有改主机Docker镜像代理。

- 官方来源：https://github.com/alibaba/nacos/releases/tag/3.1.1 ，配置依据该tag的distribution/conf/application.properties及v3控制器。
- 使用已验证且固定digest的Microsoft Java21基础镜像，官方jar/config加独立配置，非root启动。密钥通过Spring占位符注入，不经过会打印启动变量的脚本，不传秘密JVM参数。
- standalone嵌入式存储使用新的nacos-data与nacos-logs卷，不占用任何业务数据库，不触碰旧数据；只用于本期VM测试，非生产HA方案。
- server/admin/console鉴权全部开启。VM nacos/.env仅首次创建且600；管理员密码不注入容器，后续通过初始化API设定。禁用UI与access日志，秘密不输出。
- 768MB容器限额、384MB堆；全部端口仅Compose网络，使用官方v3 console readiness健康接口。
- deploy_nacos.py按已提交SHA生成镜像，Compose渲染/健康失败回退已有版本；首次失败只停止本服务，保留卷。

当前未验收：容器实际启动、鉴权、命名空间、受限客户端账号、Boot4注册发现及原接口经负载均衡转发。OpenAPI仍9个已实装身份接口，业务Flyway仍V2。

首轮实际启动失败：Nacos核心SPI早于Spring附加配置初始化，从nacos.home/conf/application.properties读取到空server identity。部署脚本已自动停止失败容器，原服务未变。修正为将非敏感占位符追加到官方主配置，不放宽鉴权、不增加默认密钥；待重新部署。

进一步核对官方EnvUtil.getCustomFileResource：additional-location必须传目录，内部会拼接application.properties；传文件列表会回退jar内默认空鉴权配置。Docker参数已按官方启动脚本改成file:/opt/nacos/conf/，并继续使用合并主配置。

配置修复后进入RocksDB初始化，JNI库因/tmp的noexec无法映射。为Nacos单独提供仅UID10001可访问的64MB可执行临时目录并指定java.io.tmpdir，普通/tmp继续noexec；保持非root/只读根目录/无权限能力，不修改数据库或容器主机策略。

## 已通过的运行子项

75ce55a服务端已健康运行；公开端口为空。verify_nacos.py通过：初始化随机管理员密码、roamly-dev命名空间、非管理员roamly-discovery账号与ROAMLY_DEV_SERVICES角色，权限限制roamly-dev:*:*的rw。真实HTTP验证本命名空间可读、其他命名空间403、用户管理403、匿名管理403。客户端配置另存nacos/client.env（600），不注入管理员密码或服务器签名密钥。

## Boot4接入（开发中）

gateway与identity引入BOM管理的Nacos discovery starter（2025.1.0.0，客户端3.1.1）。默认显式不启用发现，以保持隔离测试可重复；部署显式激活discovery配置，必填地址/用户名/密码，固定namespace=roamly-dev、group=ROAMLY、fail-fast=true。不引入配置中心动态覆盖业务参数。

Gateway继续214条精确路由；首次升级临时保留旧identity地址，identity接入完成后组合Compose移除覆盖，正式按lb://roamly-identity解析。verify_nacos_discovery.py必须检查两个真实注册实例及实际容器没有固定地址覆盖；部署仍跑原22项账号安全链路。

本地测试和依赖树已通过：gateway真实214路由，identity19项单元与数据库/Redis运行测试。实际Nacos注册和LB路由将按新SHA部署后记录，不用本地禁用发现的测试声称已验证注册。

## 最终验收与限制

服务端75ce55a、应用7cf6a39：verify_nacos_discovery.py确认真实Gateway/identity实例各1，固定namespace/group；实际Gateway容器无RAY_GATEWAY_SERVICES覆盖，22项真实账号安全场景经LB路由与单体一致，可信地址验证通过。

verify_nacos_restart.py实际重启单个Nacos，命名空间、账号、权限仍存在，客户端自动重新注册，Gateway实际业务校验返回原400。应用另完成7cf6a39→f47de0d→7cf6a39回滚与恢复，期间账号数据保留。证据见verification/nacos-discovery.json、nacos-restart.json、identity-rollback.json。

仅注册发现子项已实现：没有动态配置中心、生产集群、TLS、容量压测、Seata服务注册或其他业务服务接入。当前两应用共用一个限定roamly-dev的非管理员注册账号；后续服务可拆分身份，不能把注册账号当作业务内部调用身份。VM即时采样Nacos约660MiB/768MiB，属于测试限额验证，不代表生产容量结论。
