# 用户工作区修改审查

## `scripts/deploy_product_delete.py`

状态：保留为未提交用户修改，并从微服务测试版交付提交、部署和验证源中排除。

该修改删除了`ensure_product_media_write_env`、媒体凭据来源参数以及Product/Platform商品媒体写身份的显式环境刷新。当前`verify_product_delete.py`仍会通过Platform商品媒体内部接口验证删除流程，并注入Platform不可用场景；因此在全新或凭据轮换后的部署中，这份修改会依赖远端残留配置，不能保证从权威发布清单重建运行状态，也会回退历史提交`7bf2c299 fix(deploy): 恢复商品媒体写身份`修复的部署确定性问题。

处理结论：不擅自还原、不暂存、不提交、不用于本轮VM验收。后续若要采纳，必须先提供等价的权威凭据注入来源，并补充全新环境、凭据轮换、Platform故障、旧镜像回滚和当前恢复测试。
