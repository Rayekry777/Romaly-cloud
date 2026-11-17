# VM重启恢复验收

状态：已实现子项。2026-11-17已按当前运行清单重新复验；阶段22完整结论现由`docs/verification/operations-final.json`和`backup-restore-final.json`关闭。本文件仍只描述正常重启后的只读恢复门禁。

在仓库根目录执行：

```powershell
.venv/Scripts/python.exe scripts/verify_vm_recovery.py
```

工具使用既有SSH公钥访问授权VM，只读取远端九个`*-verified.json`发布清单、Docker允许字段和HTTP端点；不读取或输出容器环境变量，不重新部署或修改调度任务。最多等待240秒，每五秒检查一次健康。输出证据为`docs/verification/vm-reboot-recovery.json`，失败也写入`allPassed=false`，避免沿用旧成功结果。

证据同时记录执行脚本SHA-256与执行前HEAD，前者识别本次工具内容，后者仅为源码基点，不表示所有应用运行同一提交。九个服务各自镜像和提交来自VM权威发布清单。

首次门禁发现identity导出缺少两个已实现内部GET：管理员按ID权威授权、消费者内容资料。经Controller、既有测试和历史验收核对，仅以`--refresh-identity-contract`一次性刷新运行导出；此参数严格要求恰好这两个新增操作且无删除，其他变化拒绝刷新。正常复验不带该参数。其余七个业务服务导出没有差异；八服务运行操作数合计250，包含内部能力，不等于单体公开接口全部迁移完成。

必须通过的检查：

- 23个已有运行组件存在且就绪；九应用必须有真实健康检查，实际镜像与各自权威发布清单一致。
- 应用只读根保持，容器没有OOM标记；所有项目容器仅允许Gateway的8080映射主机18080，IPv4/IPv6均检查。
- 八个业务服务实际`/v3/api-docs`的HTTP方法、路径和operationId与已验收导出集合一致。
- Gateway城市、分区公开查询200；内部路径与Actuator入口404。
- HTTP检查结束后再次核对镜像、健康和端口，期间不能新增容器重启。

证据只声明正常重启后的健康、接口表面和隔离恢复；不代替交易、权限、金额、消息恰好一次业务效果、跨版本回滚或断电耐久性验收。宿主机Windows安全配置不作为项目部署脚本的一部分。
