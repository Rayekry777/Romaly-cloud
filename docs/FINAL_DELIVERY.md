# Roamly 微服务测试版最终交付

## 完成结论

- 冻结单体基线214个公开操作全部由微服务承接，方法、路径和安全声明为214/214；动态字段规范化后的业务结果无无法解释差异。
- Gateway加九个业务服务及14个基础设施组件共24个容器就绪，主机仅发布Gateway `18080`。
- 51张业务表保持唯一写入归属；九个运行库共97张非Flyway表，九个业务账号均不能跨库读取。
- 九服务均从独立空数据库运行真实Flyway到当前版本，完整表集、最新版本和最小权限跨库拒绝通过，临时库与账号全部清理。
- Mock支付、退款与结算的事务、租约、重试、账本和恢复结果已纳入最终业务证据。
- 当前SHA和上一已验证Gateway镜像完成真实回滚与恢复；带SHA-256的备份在独立internal网络和九个新卷中完成恢复，未覆盖当前环境。

## 最终门禁

| 门禁 | 结果 |
|---|---|
| Maven Reactor | 18/18模块成功；1382项，0失败、0错误、50项环境条件跳过 |
| Python | 197项测试通过；全部脚本`py_compile`通过 |
| 依赖 | 18模块`dependency:tree -Dverbose`成功；63条版本调解均由BOM/最近定义确定，唯一警告为上游Javassist 3.21.0-GA POM模型提示 |
| OpenAPI与权限 | 214/214；181条受保护路由与33条公开/可选路由无绕过、无5xx |
| 实际文档与隔离 | `/v3/api-docs`、`/v3/api-docs/identity`、`/doc.html`均200；外部`/internal/**`为404 |
| 数据库 | 9库、51业务表、97非Flyway表、9次1142跨库拒绝；9个空库迁移通过 |
| 运行与恢复 | 24容器就绪、仅18080；校验和备份、隔离恢复、回滚与重启恢复通过 |

权威机器证据：

- `docs/verification/final-delivery.json`
- `docs/verification/parity-final.json`
- `docs/verification/database-boundaries.json`
- `docs/verification/flyway-empty-databases.json`
- `docs/verification/operations-final.json`
- `docs/verification/backup-restore-final.json`

## 本期边界

本期完成口径为单虚拟机测试版，金融渠道保持Mock。TLS/mTLS、多实例服务、多Broker高可用、异机加密备份、真实金融渠道、生产数据库在线迁移/双写/切换列入后续生产化清单，不降低本期214项业务对齐结论。

用户工作区中的`deploy_product_delete.py`修改已审查并保留为未提交状态，未进入任何交付提交或验证，详见`docs/USER_CHANGE_AUDIT.md`。
