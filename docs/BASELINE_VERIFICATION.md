# 单体对齐基线验收

源提交 `61530c8` 保持不变。隔离基线数据库与微服务数据库分别使用不同 Compose 项目、容器和数据卷；采集工具通过仅绑定本机回环的 SSH 转发访问。

## 已采集

- 214 项实际 Controller 映射、operationId、公开/可选/强制鉴权、登录域、幂等要求和服务归属。
- 51 张表的字段、主键、唯一约束与索引。初始化仅在新的空库执行抽取后的 CREATE 和开发种子，禁止运行原 DROP 初始化。
- 真实单体启动后的 `openapi-runtime.json`，区别于早期使用 Mock 业务依赖的 `openapi-mvc.json`。
- `runtime-samples.json`：19 项真实数据库/Redis 的 HTTP 结果。包括城市、分类、用户资料、非法输入、三登录域隔离、限购、确认订单、下单、重复下单、幂等指纹冲突、支付、重复支付、订单归属隐藏和券包。
- 重复支付后数据库断言：一张用户券、一条 PAYMENT_FROZEN 分录、账本金额等于支付金额。ID 按字符串返回。

## 当前微服务覆盖矩阵

冻结的`operations.json`只保存单体采集事实，不再被后续微服务实施状态覆盖。`scripts/verify_public_api_inventory.py`以该214项基线、九份已部署OpenAPI、Gateway精确路由和`implementation-status.json`生成当前证据：

- `implementation-matrix.json`记录214项单体与微服务operationId、响应声明、安全声明、部署证据和实施状态；当前为213项“已实现”、Discovery 1项“开发中”。
- `contract-drift.json`显式保留128项运行时operationId差异、响应声明差异、86项内部接口和14项已审查导出别名；这些文档差异不能自动解释为业务结果差异。
- 门禁要求微服务公开方法与路径覆盖214/214、额外部署接口只能位于`/internal/**`、Gateway完整覆盖基线并只允许固定14项导出别名、安全声明214/214一致。

当前矩阵证明公开接口表面和既有实施证据覆盖，不替代阶段21的全业务结果、金额、并发和故障对比验收。Discovery只有在Seata商品分支、完整查询对齐和性能门禁通过后才能从“开发中”调整为“已实现”。

## 采集边界

- 关闭后台调度以避免验收期间自动关单、清理或结算；调用真实 Controller、业务 Service、Mapper 和 Redis，不 Mock 业务依赖。
- 使用原单体 MOCK 短信和支付模式。验证脚本注册独立测试买家，每次运行留下新增的业务事实，不重置或删除数据。
- 密码、手机号、会话令牌不写入已提交响应样例。动态 ID、时间和随机昵称需要在未来对比器中使用关联映射；不能只做原始 JSON 字节对比。
- 基线 19 项不代表 214 项业务全量验收；核销、退款、结算、并发、异常恢复与全权限矩阵仍待补齐，阶段 2 保持开发中。
- 原单体历史 Controller/OpenAPI 测试预期仍为 213，缺少平台补贴接口，保留在历史偏差文件；没有修改原测试来隐藏该差异。
- 完整运行时启用的 Knife4j 将操作ID转换为 `Controller_方法名`；早期MVC隔离探针未加载该增强，因此保留了注解值。逐操作清单现以真实运行时值为准，另存 `annotationOperationId` 便于追溯；HTTP路径与方法没有变化。

## 复现

使用专用 SSH 密钥，先运行 `scripts/prepare_baseline_runtime.py`，再运行 `scripts/capture_business_baseline.py`。Python 依赖为 Paramiko 与 PyMySQL；本机需要编译过的单体和对应 Surefire 类路径证据。真实环境文件仅保存在忽略的 `.runtime` 和权限 600 的 VM 目录。
