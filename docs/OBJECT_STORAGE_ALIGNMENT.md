# 对象存储对齐

updatedAt: 2026-10-15
status: SeaweedFS 4.47 内网基础部署与platform临时经营媒体接入已实现

## 选型变更

原计划的MinIO社区版已于2026-04-25归档，最后社区容器停留在2025版本，后续安全修复仅存在于商业产品。为满足“使用当前主流维护版本”的要求，对象存储运行时改为仍持续发布的SeaweedFS 4.47。应用仅依赖标准S3 API，`business_media_asset`和`media_asset`结构、对象键、私有访问与业务生命周期规则不变。

官方依据：[MinIO归档仓库与安装说明](https://github.com/minio/minio)、[MinIO归档后安全公告示例](https://github.com/minio/minio/security/advisories/GHSA-xh8f-g2qw-gcm7)、[SeaweedFS 4.47发布记录](https://github.com/seaweedfs/seaweedfs/releases/tag/4.47)和[SeaweedFS官方Docker说明](https://github.com/seaweedfs/seaweedfs/blob/master/docker/README.md)。

## 运行边界

- 固定镜像摘要，不使用浮动latest；运行进程使用部署账户的非root`1000:1000`，只读根文件系统并移除Linux capabilities。
- 数据只保存在独立命名卷，凭据和S3身份配置只存在虚拟机权限0600目录，仓库仅提供脱敏变量名。
- S3、Master、Filer、Volume和管理端口均不映射到宿主机；业务服务只通过Compose内网访问`http://seaweedfs:8333`。
- 使用`roamly-business`私有桶，匿名访问必须拒绝；platform账号只具备Read、List和Write，不具备Admin。
- 禁止删除对象存储数据卷；容器重建必须验证已有对象仍可读取。

## 当前缺口

platform已完成临时经营媒体上传、商户鉴权读取、临时删除、申请媒体命令以及商户头像准备/释放命令的真实VM验收。头像释放已实际删除私有S3对象并清除重试标记，merchant公开头像接口及两处中断窗口、并发和回滚恢复也已通过。后台无人重试自动收敛、商品绑定、清理调度和过期扫描仍未实现。断电、多节点复制和异机备份也未验收。

## 真实验收

提交`def5b35`使用固定镜像摘要部署到VM。受限S3账号真实完成Put/Get/Delete；在对象写入后强制重建SeaweedFS容器，原对象仍可逐字节读取，再执行删除。匿名桶访问返回403。容器以`1000:1000`运行、根文件系统只读、全部capability移除，凭据与S3身份文件权限为0600。

VM当前11个容器健康，仅Gateway映射宿主机18080；SeaweedFS只显示容器内部声明端口，没有宿主机绑定，最近受限日志无ERROR/FATAL。提交`882b7b5`的platform经Gateway和merchant权威接口写入、读取并删除私有对象，25项业务场景与单体一致；提交`fb39fc0`的申请媒体续租/绑定只修改元数据，10项内网命令与失败回滚检查通过。证据见`docs/verification/seaweedfs-deployment.json`、`business-media.json`和`platform-media-commands.json`；不覆盖断电、多节点复制和异机备份。
