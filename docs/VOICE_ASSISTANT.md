# 消费者语音助手联调指南

当前为本地实现。服务端的助手、音频、交易默认关闭，小程序只在开发版显示入口。生产数据库、外部模型、真机和支付均未连接。本指南与本仓代码配套。

## 在 IDEA 启动

使用 JDK 21，按根 pom 导入 Maven，使用项目现有本地配置。不要在仓库提交密钥。

沿用现有服务环境。trade 先在隔离库验证并应用 [Flyway V7](../roamly-trade/src/main/resources/db/migration/V7__voice_trade_action.sql)，负责卡片、本人查询和确认。新增的 roamly-voice 使用 com.roamly.voice.VoiceApplication，无独立 MySQL。保持 identity、merchant、content、discovery、product、trade 及原交易依赖可用，最后通过 Gateway 接入小程序。

- 语音服务设置 SERVER_PORT、REDIS_HOST、REDIS_PORT、REDIS_PASSWORD。启用 discovery profile，设置 NACOS_SERVER_ADDR、NACOS_USERNAME、NACOS_PASSWORD，默认命名空间 roamly-dev，分组 ROAMLY。默认不开服务发现，仅适合测试或自行提供 Feign 目标。网关按 lb://roamly-voice 寻址，也可覆盖 ray.gateway.services.voice。
- roamly-voice 调用 identity 使用 RAY_INTERNAL_KEY_ID 和 RAY_INTERNAL_PRIVATE_KEY。调用 trade 使用另一组 VOICE_TRADE_KEY_ID 和 VOICE_TRADE_PRIVATE_KEY。分别将对应公钥追加到目标的 INTERNAL_TRUSTED_KEYS_JSON，保留所有现有信任项。caller 固定为 roamly-voice，identity 仅授予 identity.consumer.verify，trade 仅授予 trade.voice.propose。内部 POST /internal/v1/voice/proposals 不发布到网关。
- 公开门店、商品、笔记和点评由只读 Feign 查询。用户凭证只转交身份与交易所需接口。交易确认和结果查询由网关直接交给 trade。VOICE_ACTIONS_ENABLED 在 trade 设置，其余语音配置在 voice 设置。需要聚合调试文档时同时开启 VOICE_DOCS_ENABLED 和原网关文档开关。
- 网关支持下表原路径和 /api 前缀。HTTP 操作清单保留冻结的 214 项、14 项别名，另增加 5 项助手操作。WS 独立匹配 Upgrade。反向代理需透传两个握手请求头和 Upgrade。上线前另行核验 Nacos 注册、限流、Seata 库存回滚、Redis 连接和 WSS，现有测试 VM 未变更。

## 配置和启用顺序

| 变量 | 作用 |
|---|---|
| `VOICE_ENABLED=true` | 开启登录后的会话和文字问答。无模型密钥时使用中文规则解析 |
| `DASHSCOPE_API_KEY` | 只注入助手所在进程。提供意图模型、语音识别和合成所需凭据 |
| `VOICE_AUDIO_ENABLED=true` | 配合有效密钥签发音频票据。默认识别 paraformer-realtime-v2，合成 cosyvoice-v2 / longwan_v2 |
| `VOICE_MODEL`、`VOICE_ASR_MODEL`、`VOICE_TTS_MODEL`、`VOICE_SPEAKER` | 覆盖默认模型和音色，需实际账号有权调用，意图默认 qwen-plus |
| `VOICE_ORIGIN` | WS 允许的来源，默认 https://servicewechat.com |
| `VOICE_ACTIONS_ENABLED=true` | 由交易所在进程控制出卡与提交。完成数据库、计价、回滚及并发验证后再打开 |

先做文字只读联调，再接通 HTTPS/WSS 与模型，最后开放交易。开关由启动配置读取，修改后重启对应实例。小程序通过 `config/env.ts` 选择 API 根地址，WS 跟随相同主机和路径前缀。真机需要实际可访问的合法域名、麦克风授权和隐私说明。客户端不会获取模型密钥。

## v1 协议

请求沿用消费者 Bearer 和统一结果信封，ID 均为字符串。只在用户同意真实定位时上传坐标。临时转写不调用业务。文字与最终转写共用一个带身份的 HTTP 入口，完整卡片随响应返回。音频通道只负责识别和播报。

| 方法与路径 | 调用约定 |
|---|---|
| POST /v1/voice/sessions | 首次传 cityCode、可选 longitude/latitude 及 sourceType + sourceId。来源为 SHOP、PRODUCT、ORDER、VOUCHER。重连传 sessionId，取最新 contextVersion 与新票据 |
| POST /v1/voice/sessions/{sessionId}/turns | 传 turnId、text、contextVersion。读取 caption、cards、activeActionId 与下一版本。同一轮重试复用原 turnId，不能换正文 |
| DELETE /v1/voice/sessions/{sessionId} | 主动退出，撤回未提交提议 |
| POST /v1/voice/actions/{actionId}/confirm | 仅由点击确认触发，正文只传 sessionId。报价、用户、数量、标的均由服务端确定 |
| GET /v1/voice/actions/{actionId} | 核对本人提交结果，超时先查原操作。只有 SUCCEEDED 并返回 orderId 才按成功展示 |
| WS /v1/voice/ws | 发送 Authorization 和 X-Voice-Ticket 请求头，30 秒内使用一次。ready 后发 turn.start、16 kHz 单声道 16 位 PCM 二进制、turn.end。接收 asr.partial 与 asr.final。speak 只能引用服务端留存的 turnId，audio.start 与 audio.end 间传 PCM。新轮次或 interrupt 停止旧轮次 |

会话空闲约 30 分钟过期，最新轮次响应缓存 10 分钟，更新通过 Redis 锁和 Lua 完成。登录凭证不放进 URL 和会话缓存。模型仅接收替换长数字后的本轮文字和上一列表类型，不传业务卡片原文。语音会发送给配置的识别服务，播报内容会发送给合成服务。上线前审查数据处理范围和用户授权。

## 联调验收与回退

1. 从首页问“两个人，预算200元吃火锅”，选择合计或人均。按本页实际记录筛选，翻页用“换一批”。门店人均由元转换为分，券价和订单金额已经是分。
2. 问“第二家评价怎么样”“看看套餐”“对比套餐”“买第一个”“改成两份”。旧卡应失效。试说“确认下单”，再说“算了”，均不得生成订单。重新发起并点击卡片，订单应为待支付，支付必须到原订单页手动发起。
3. 改价、售罄、限购、切换用户、过期、并发点击以及断线时核对订单和库存。测试“查待支付订单”“取消第一单”，只允许取消本人待支付订单。在测试环境核对取消与支付竞争时的最终库存和状态。
4. 券包仅显示摘要，快过期为未来七天内。用多门店、已退款、过期和其他账号的券验证过滤。没有定位或麦克风权限时核对城市推荐和文字兜底。
5. 紧急停用先关闭所有交易实例的 VOICE_ACTIONS_ENABLED，保留结果查询和常规订单功能。隐藏入口，再停音频与会话，等旧卡两分钟有效期结束再回退接口。保留表和订单，核对结果未明的操作。仅关闭 VOICE_ENABLED 不会撤销已出卡的提交权限。

## 独立构建和同步

本仓可单独运行 `mvn -B -ntp test` 和 `python scripts/verify_voice_core.py`。对照版本时加 `--compare 另一后端根路径`。清单只涵盖对话源码、共同用例和提示词。审查变更后用 `--refresh 版本号 --source 来源提交号` 更新清单。初次本地实现无提交号，标记为 working-tree。框架、鉴权、交易适配与部署配置分别维护。
