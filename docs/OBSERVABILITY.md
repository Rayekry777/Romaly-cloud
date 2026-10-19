# 运行观测对齐

阶段20整体开发中；当前五个运行服务的指标采集子项已实现。完整日志、追踪、仪表盘和通知能力尚未完成。

## 指标边界

- `roamly-gateway`、`roamly-identity`、`roamly-merchant`、`roamly-platform`、`roamly-trade`使用Spring Boot BOM管理的`micrometer-registry-prometheus`，当前依赖树解析为1.16.7。
- 每个服务的管理端口固定为容器网络内`9090`，只暴露`health`与`prometheus`两个Actuator端点；业务端口继续为`8080`。
- 指标附带固定`application`标签。指标只用于运行观测，不能作为库存、金额、权限、订单、券、退款、核销或账本判断依据。
- Gateway宿主机只映射业务端口`18080:8080`。`/actuator/health/readiness`和`/actuator/prometheus`在宿主机入口均必须返回404。
- Prometheus通过Compose内部网络按服务名抓取，不持有数据库、Redis、RocketMQ、S3、服务身份或用户Token。

## Prometheus运行约束

- 使用官方Prometheus 3.14.0镜像，并在真实部署时记录不可变摘要与镜像非root用户。
- 配置与告警规则只读挂载；TSDB使用独立`prometheus-data`卷，保留7天。
- 容器使用只读根文件系统、删除全部Linux capability、启用`no-new-privileges`，不映射任何主机端口。
- 配置上线前必须通过`promtool check config`。部署后必须确认五个目标均为`UP`，且每个目标同时包含JVM指标和正确的应用标签。
- 本阶段禁止删除或重建业务数据卷；Prometheus失败只定向回滚Prometheus或相应服务到上一已验证镜像。

## 首批规则

| 规则 | 条件 | 当前范围 |
|---|---|---|
| `RoamlyServiceUnavailable` | 任一Roamly抓取目标连续1分钟不可用 | 规则装载与状态计算 |
| `RoamlyHighServerErrorRate` | 单服务5分钟请求窗口中5xx比例持续超过5%达5分钟 | 规则装载与状态计算 |

当前没有Alertmanager或外部通知接收端，因此不能声称告警通知已实现。Grafana、Loki、Tempo、OpenTelemetry链路追踪、业务指标和正式告警路由仍属后续子阶段。

## 验收

本地必须通过五模块依赖树、相关模块测试与聚合打包，并检查Python部署脚本语法和Prometheus YAML。VM必须验证配置、五目标采集、JVM应用标签查询、告警规则运行时装载、外部Actuator隔离、只读根文件系统、无额外发布端口和现有业务健康。真实证据写入`docs/verification/prometheus-deployment.json`；只有该证据生成并与当前SHA一致后，指标子项才可标记“已实现”。

VM最终验收已完成：五个服务镜像来自`845eebc`，Prometheus部署与规则验收来自`7352504`；五个目标全部`UP`，`jvm_info`包含五个正确应用标签，两条告警规则已由运行时API返回。`/actuator/health/readiness`与`/actuator/prometheus`从Gateway公网入口均为404；Prometheus容器无主机端口、使用非root用户`nobody`、只读根文件系统和独立7天TSDB卷。只有Gateway继续发布18080。本指标子项标记“已实现”，证据见`verification/prometheus-deployment.json`。
