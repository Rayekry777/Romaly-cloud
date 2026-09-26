# Roamly Cloud

Roamly Cloud 是现有 Roamly 模块化单体的独立微服务实现。

- 单体行为基线：Roamly 仓库提交 61530c8
- 根开发契约：BACKEND_DEVELOPMENT.md
- 数据库边界：DATABASE_SCHEMA.md
- 当前进度：[实施与提交总结](docs/DELIVERY_PROGRESS.md)。22阶段尚未全部完成，不能作为完整单体替代品。
- 测试入口：`http://192.168.126.129:18080/api/v1/**`。目前已验收identity的27项公开操作与platform审计查询1项；另已验收身份域内部审计接收；管理员认证和账号治理审计已接入真实生产链路；商户、交易资金等其他业务仍待迁移。
- 虚拟机：`ub001@192.168.126.129`，专用SSH公钥；目录 `/home/ub001/roamly-cloud`。仅Gateway对外发布端口。

## 开发与验收

Java21、Maven3.9、Python3；Python依赖见 `scripts/requirements.txt`。真实配置只保存在忽略的 `.runtime` 和VM受限目录，模板为 `deploy/.env.example`。

```powershell
python scripts/verify_ownership.py
python scripts/verify_service_boundaries.py
python scripts/test_service_boundaries.py
mvn -B -pl verification/boot4-probe,roamly-gateway -am test
python scripts/verify_service_migrations.py
python scripts/verify_event_storage.py
python scripts/verify_identity_runtime.py
```

后3项通过SSH访问隔离VM依赖，不使用原单体数据库。业务基线采集见[真实基线说明](docs/BASELINE_VERIFICATION.md)，事件组件范围见[事件记录](docs/EVENT_STORAGE.md)。

## VM运行操作

在VM的 `/home/ub001/roamly-cloud/core` 执行 `docker compose ps` 查看核心依赖，`docker compose logs --tail 50 mysql redis` 查看受限日志。核心依赖启动为 `docker compose up -d --wait`，暂停为 `docker compose stop`，不删除卷。

应用部署使用 `scripts/deploy_gateway.py`、`scripts/deploy_identity_auth.py` 与 `scripts/deploy_platform.py`，先提交代码并打包，再按SHA构建镜像、检查配置、定向更新、等待健康和实测HTTP。已验证版本与路径记录于 `docs/verification/*deployment.json`。应用回滚演练脚本为 `scripts/verify_identity_rollback.py`，必须指定已验证的完整历史SHA。

禁止执行 `down -v`、删除数据卷、覆盖远程真实env，或把中间件端口发布到主机。Docker提示其他Compose分组为orphan时，不执行remove-orphans。

Gateway与identity新增必填GATEWAY_FORWARDING_KEY（32随机字节的64位hex），IDEA显式注入，模板deploy/gateway-identity.env.example。部署脚本只在VM gateway-identity/.env不存在时创建并置600，不覆盖core/.env；两服务按同一键验签地址。测试脚本自动生成临时键，实际入口地址验证见scripts/verify_gateway_address.py。

Nacos3.1.1已部署并验证发现、鉴权和重启恢复。部署前执行scripts/verify_nacos.py创建/校验受限客户端配置，随后按已提交SHA部署Gateway与identity；scripts/verify_nacos_discovery.py确认真实注册且无固定地址覆盖。详见docs/NACOS_ALIGNMENT.md。

审计接收与事务幂等：[接收契约与验收](docs/AUDIT_INGESTION.md)。跨版本恢复使用 `scripts/verify_platform_rollback.py --previous-evidence-commit <保存已验证部署证据的提交>`；不降级数据库，旧版本无接收能力时由后续生产端保留待投递命令。

[管理员认证审计与恢复](docs/IDENTITY_AUDIT_DELIVERY.md)：目前使用临时HTTP Outbox投递，RocketMQ/XXL-JOB尚未完成。VM验证包含平台中断、identity重启和同一命令重放。


[RocketMQ基础部署与恢复](docs/ROCKETMQ_ALIGNMENT.md)：5.3.1 NameServer/Broker已在VM内网运行，真实发送/查询和保留卷重建恢复通过。部署使用`scripts/deploy_rocketmq.py`，恢复验收使用`scripts/verify_rocketmq.py`。业务ACL、Topic映射、生产消费和死信仍待接入，当前审计继续HTTP Outbox。
