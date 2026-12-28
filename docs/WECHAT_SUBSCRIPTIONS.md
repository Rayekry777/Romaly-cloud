# 微信一次性订阅

## 账号与范围

当前开发账号可查询的类目为公关/推广/市场调查（776）。本次在 576 个公共模板中选择以下 5 个一次性模板。公共标题编号不能用来请求订阅。每个小程序须用自己的账号选用模板，再同步微信返回的私有模板 ID。不要把开发环境 ID 复制给其他应用。

| 主题 | 微信标题 | 公共编号 | 关键词顺序 | 业务条件 |
| --- | --- | --- | --- | --- |
| PAY | 订单超时提醒 | 15769 | 1,2,3 | 订单待支付且距离截止 15 秒至 5 分钟 |
| VOUCHER | 优惠券即将过期提醒 | 4232 | 6,4,5 | 券已生效、可用且剩余次数大于零，距离过期 15 秒至 24 小时 |
| ORDER | 订单状态通知 | 5880 | 1,2,4 | 授权后发生的支付或取消 |
| REFUND | 退款通知 | 39461 | 7,1,5 | 申请、审核、开始执行或处理结果更新 |
| SUPPORT | 咨询回复通知 | 3065 | 7,5 | 消费者本人发起的工单收到新公开客服回复 |

只处理授权后符合条件的单次提醒。临期提醒可针对已有订单或券。多笔同时满足时按最早到期或最近变更选一笔。用户在订阅页授权的是主题，未绑定某笔具体订单。工单仅传咨询单号和时间。金额在业务库中以分存储，发送前转元。通知仅携带来源环境和 32 位随机索引。7 天内通过 POST /v1/users/me/subscriptions/open 核对原环境与当前用户，目标页再次校验业务权限。跨环境不自动打开或切换账号。

## 配置与上线顺序

1. 为本环境生成一对独立的 Ed25519 签名密钥。身份服务设置 WECHAT_FACT_PRIVATE_KEY（PKCS#8 DER 的 Base64）。交易、财务、客服服务分别注入 WECHAT_FACT_PUBLIC_KEY（X.509 公钥 DER 的 Base64）。不要提交任何密钥或打印带令牌的请求地址。
2. 先部署 trade V9、finance V10、support V4，后部署 identity V8 和 gateway。身份服务复用登录的 WECHAT_MINIAPP_APP_ID 与 WECHAT_MINIAPP_APP_SECRET。显式设置 WECHAT_SUBSCRIBE_STATE 为 developer、trial 或 formal，默认 disabled。开发环境使用 developer。该值控制微信消息跳转的小程序版本，不会把真实投递变为模拟发送。
3. 超级管理员进入「系统管理 → 微信订阅」。同步只读取微信已选模板，按标题、一次性类型及完整字段顺序匹配。模板变化会停用并撤销等待授权。接口异常保留原配置。检查业务链路对每个业务查询使用空目标，不申请授权或投递消息。分别启用已通过的主题。
4. 微信真机打开「我的 → 业务提醒与微信订阅」，选一个主题后点「订阅一次」。用户主动同意后，客户端向后端报告结果。客户端不能指定接收人、跳转地址或正文。授权回执是本地意愿，微信在发送时最终核验资格。用户可撤销等待中的本次提醒，平台不会修改微信系统设置。
5. 联调使用专用测试账号和真实业务事件。核对后台返回码、服务通知实收及跳转页。调试期间未经同意不得向其他用户发送测试消息。无授权时检查配置、路由、鉴权及业务读取即可。
6. 回退先停用相关主题，保留订阅日志和去重记录，按发布前备份恢复镜像及环境变量。已提交给微信的请求无法撤回。

## 单体开发环境

应用启动前运行 scripts/wechat-subscriptions.sql，重新建库则使用包含相同表的 schema-init.sql。单体在自己的数据库核验订单、券、退款和客服事实，无需调用微服务。配置登录凭据和 WECHAT_SUBSCRIBE_STATE 后使用同一管理流程，未配置时仅提供站内提醒。两个环境的授权记录和短链接分别保存在本地，不能通用，同一个微信应用的实际订阅资格由微信统一核验。测试时应只启用当前联调环境。

## 接口与故障处理

外部路径由网关添加 /api 前缀。消费者使用 GET 和 POST /v1/users/me/subscriptions 查询配置和提交单主题选择。管理端使用 GET 和 PUT /v1/admin/subscriptions，POST /v1/admin/subscriptions/sync 及 /check。所有管理操作要求 SUBSCRIPTION_MANAGE。只读内部接口不公开路由，签名绑定服务、路径、时间与追踪标识，使用服务本地 nonce 表去重。

身份服务每轮最多核对 50 个等待任务，结束后间隔 20 秒继续。调用微信前原子占用授权并写入唯一业务事件。失败区分业务查询失败、微信拒绝和结果未知。查询失败保留待发意愿。微信请求已发出或响应不明时不自动重发。进程中断超过 5 分钟的在途任务标记为未知。微信返回 0 只表示已受理，最终收件和跳转需要真机确认。

参考 [微信模板选用](https://developers.weixin.qq.com/miniprogram/dev/server/API/mp-message-management/subscribe-message/api_addwxanewtemplate.html)、[用户授权](https://developers.weixin.qq.com/miniprogram/dev/api/open-api/subscribe-message/wx.requestSubscribeMessage.html) 和 [微信订阅发送](https://developers.weixin.qq.com/miniprogram/dev/server/API/mp-message-management/subscribe-message/api_sendmessage.html)。
