# Nacos注册中心实施（开发中）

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
