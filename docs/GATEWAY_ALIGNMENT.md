# 网关逐操作路由验收

网关读取受版本控制的214项路径/HTTP方法/operationId/服务归属。生成器来源是审查过的单体清单；不存在宽前缀后备路由或自动注册发现路由。

- `/api/v1/**` 去掉 `/api` 后保留原单体路径；明确列出的 `/v1/**` 也可直接访问。
- 字面路径先于参数模板，禁止尾随斜杠自动匹配。未知路径和未声明方法返回404。
- 外部 `/internal/**` 与 `/api/internal/**` 在路由前拦截；拒绝含路径编码、路径参数及重复分隔符的歧义路径。
- 去除外部伪造的服务身份、内部用户上下文、Seata XID 及转发地址头。保留 opaque Bearer 交给业务服务鉴权；校验或生成请求ID。
- 测试通过真实HTTP逐项检查214操作的目标服务、方法、路径和身份头清理。9个独立测试上游只验证路由，不模拟业务成功。
- 业务服务未注册时返回503，不提供成功降级。

## 当前状态

阶段7在本期测试版范围内已实现。214项单体基线路由及14项已审查导出别名均使用“HTTP方法+精确路径”；外部内部路径隔离、九服务Nacos转发、显式CORS白名单、Redis DB4逐路由限流、九服务文档目录、SSE和WebSocket均有当前运行证据。首次`ce289b7`运行门禁识别出Cloud Gateway将Redis连接错误转换成`allowed=true + remaining=-1`的失败哨兵并自动回滚；`784fd92`修复后将该哨兵稳定转换为503，`dcf92a1`恢复业务容量20/40并完成真实429、Redis停机503及恢复、九份OpenAPI和唯一18080端口验证。当前版本又完成管理SSE 10项、商户WebSocket双Platform实例17项及`784fd92 → dcf92a1`不可变镜像回滚恢复演练。此网关不能代替业务服务执行资源归属与权限检查。

## CORS、限流与文档

- CORS只接受`GATEWAY_CORS_ALLOWED_ORIGINS`中的精确Origin，启动时拒绝`*`；允许凭据时不使用通配来源，只开放业务所需方法和`Authorization`、`Content-Type`、`Idempotency-Key`、请求ID头。
- Spring Cloud Gateway `RedisRateLimiter`固定使用Redis DB4，测试版按路由维度使用每秒20、突发40的令牌桶。键由路由ID与Bearer或TCP地址的SHA-256摘要组成，不把Token原文写入Redis、响应或日志。每个业务操作、导出别名、媒体读取和WebSocket握手独立计数；耗尽返回带请求ID的`429 GATEWAY_RATE_LIMITED`，Redis不可用时失败关闭为`503 GATEWAY_RATE_LIMIT_UNAVAILABLE`。部署门禁并发发起超过突发容量的请求验证429，验收后不把1/2的探针参数遗留给业务流量。
- 文档默认关闭；`discovery`测试环境可显式启用。`/v3/api-docs`只描述Gateway索引，`/v3/api-docs/{service}`仅代理固定九服务，`/v3/api-docs/swagger-config`为Knife4j提供固定目录，`/doc.html`为唯一UI。`/swagger-ui.html`和`/swagger-ui/**`在所有环境保持404；`prod`配置显式关闭API文档、Knife4j入口和相关静态资源。

虚拟机部署使用 `scripts/deploy_gateway.py`，输入必须是已提交版本及对应JAR；部署前要求根盘使用率低于75%、可用空间不少于15GiB且既有RocketMQ Broker健康，并比较应用JAR内嵌的`roamly-api`和`roamly-infrastructure`与当前聚合构建产物，旧字节码直接拒绝上传。镜像标记Git SHA后固定本机内容寻址的image ID。Java基础镜像固定拉取后的digest；只有18080对外发布。失败恢复上一次已验证版本；首次部署失败只停止gateway。已完成7cf6a39→f47de0d→7cf6a39应用回滚与恢复，数据保留；详见verification/identity-rollback.json。

每次新SHA的部署证据都重新把实时连接和回滚演练标记为未验证，只保留上一已验证版本的`gitSha/imageId/release`作为精确回滚目标；禁止继承旧版本的`verifiedAt`或完成标记。当前`dcf92a1`证据已绑定运行image ID和release，上一版本`784fd92`同样三重绑定。演练先定向切换上一镜像并验证城市接口、文档、内部路径拒绝与唯一18080端口，再在`finally`恢复当前镜像并复验相同公共面；未删除镜像、容器、网络、数据卷或业务数据。证据见`verification/gateway-deployment.json`、`gateway-rollback.json`、`platform-realtime.json`和`merchant-websocket.json`。

镜像构建成功并取得内容寻址image ID后，远程release只保留Compose、Dockerfile与健康检查类，删除可由本地聚合构建重建且不参与运行/回滚的上传JAR；当前和上一已验证镜像本身必须保留。该规则用于避免每个Gateway SHA额外常驻约151MB重复制品，不涉及容器、镜像、卷、配置或业务数据。

本期本地Maven完成编译和打包，VM仅组装非root运行镜像；按用户本地Compose测试要求，不建立未经授权的镜像发布或跨仓CI/CD。

Java运行镜像使用Microsoft官方OpenJDK21 Ubuntu发行版，拉取后固定digest。原Docker Hub Java镜像拉取超时，未改机器已有镜像代理；JDK版本保持21。健康检查使用编译后的Java探针，不依赖基础镜像是否预装curl或wget。

## 2026-09-19 可信客户端地址（已实现）

Gateway只从TCP连接读取地址，清除外部转发和内部头后，签发HMAC-SHA256地址证明。证明绑定下游实际方法/路径/原始查询串、requestId和Bearer，携带独立随机nonce与30秒时间窗。identity验签并以Redis SET NX保留nonce 65秒，成功后才替换getRemoteAddr；重放/篡改拒绝401，去重存储不可用返回503。两个应用均禁止框架自动相信Forwarded头。该证明只用于客户端地址，不能调用/internal或绕过登录权限；服务身份与Feign仍待实现。

独立GATEWAY_FORWARDING_KEY为32随机字节hex，部署账户在VM gateway-identity/.env一次性生成，权限600；脚本拒绝覆盖或忽略异常现有配置。只注入gateway和identity，不修改core/.env。真实密钥不进仓库、镜像或日志。IDEA需显式设置同一变量；集成测试自动生成临时值。

已通过2项协议防篡改/时钟测试、214路由逐项签名HTTP校验、真实Redis重放和按不同地址分别计数测试；新增Redis失败拒绝测试。Gateway新增仅公共基础设施库依赖，解析Spring7.0.9/Gateway5.0.3一致，真实WebFlux应用启动通过；未引入MVC或业务Mapper。

限制：该证明确认入口元数据，不签业务请求体；只适用于封闭Compose网络内的地址转发。密钥持有服务视为可信入口，后续服务身份、网络分区及密钥轮换需独立验收，不宣称已经实现mTLS或全面服务身份。

VM验收：f47de0d的Gateway/identity均健康；verify_gateway_address.py核对真实TCP地址对应的Redis失败次数，外部伪造转发头不可避开第五次锁定。证据verification/gateway-address.json。

Nacos接入开发中：ROAMLY组、roamly-dev命名空间；不启用宽前缀自动发现路由，214项固定路由的lb目标由注册中心解析。部署完成前不撤销旧服务可用路由，组合部署完成后核对实际容器没有固定地址覆盖。

Nacos发现最终验收已通过：7cf6a39实际容器无固定上游覆盖，两个服务注册、真实HTTP、注册中心重启恢复与应用回滚均有证据。
