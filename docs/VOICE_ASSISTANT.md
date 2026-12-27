# 消费者语音助手联调指南

微服务开发机已通过网关与微信开发者工具联调。当前环境使用本地规则，未注入模型密钥或开启音频。代码默认关闭助手、音频和交易三个开关，部署时分别启用。

| 已验证 | 仍待验证 |
|---|---|
| 登录后文字找店、套餐查价、订单查询、购买预览和撤回。96 元套餐的确认卡生成约两秒后剩余 118 秒，撤回后测试库仍为 52 单 | 模型调用、WSS 录音及播报、真机权限、微服务确认提交与取消的完整链路、Seata 故障回滚 |

[开发机配置及验收记录](DEV_VM_129.md) · [网关操作归属](baseline/voice-operations.json) · [配置参考](CONFIGURATION.md#roamly-voice)

## 在 IDEA 启动

使用 JDK 21，按根 pom 导入 Maven，使用项目现有本地配置。不要在仓库提交密钥。

沿用现有服务环境。trade 先在隔离库验证并应用 [Flyway V7](../roamly-trade/src/main/resources/db/migration/V7__voice_trade_action.sql)，负责卡片、本人查询和确认。新增的 roamly-voice 使用 com.roamly.voice.VoiceApplication，无独立 MySQL。保持 identity、merchant、content、discovery、product、trade 及原交易依赖可用，最后通过 Gateway 接入小程序。

- 语音服务设置 SERVER_PORT、REDIS_HOST、REDIS_PORT、REDIS_PASSWORD。启用 discovery profile，设置 NACOS_SERVER_ADDR、NACOS_USERNAME、NACOS_PASSWORD，默认命名空间 roamly-dev，分组 ROAMLY。默认不开服务发现，仅适合测试或自行提供 Feign 目标。网关按 lb://roamly-voice 寻址，也可覆盖 ray.gateway.services.voice。
- roamly-voice 调用 identity 使用 RAY_INTERNAL_KEY_ID 和 RAY_INTERNAL_PRIVATE_KEY。调用 trade 使用另一组 VOICE_TRADE_KEY_ID 和 VOICE_TRADE_PRIVATE_KEY。分别将对应公钥追加到目标的 INTERNAL_TRUSTED_KEYS_JSON，保留所有现有信任项。caller 固定为 roamly-voice，identity 仅授予 identity.consumer.verify，trade 仅授予 trade.voice.propose。内部 POST /internal/v1/voice/proposals 不发布到网关。
- 公开门店、商品、笔记和点评由只读 Feign 查询。用户凭证只转交身份与交易所需接口。交易确认和结果查询由网关直接交给 trade。VOICE_ACTIONS_ENABLED 在 trade 设置，其余语音配置在 voice 设置。需要聚合调试文档时同时开启 VOICE_DOCS_ENABLED 和原网关文档开关。
- 网关支持下表原路径和 /api 前缀。HTTP 操作清单保留冻结的 214 项、14 项别名，另增加 5 项助手操作。WS 独立匹配 Upgrade。反向代理需透传两个握手请求头和 Upgrade。网关聚合语音契约时需设置 `GATEWAY_DOCS_ENABLED=true` 和 `VOICE_DOCS_ENABLED=true`。

### 从文字查询开始

1. 在 `roamly-voice` 设置 `VOICE_ENABLED=true`，保持 `VOICE_AUDIO_ENABLED=false`，暂不注入模型密钥。在 `roamly-trade` 保持 `VOICE_ACTIONS_ENABLED=false`。即使仅做查询，也要按上文配置内部身份。
2. 小程序开发版使用 `http://192.168.126.129:18080/api`，媒体根地址为 `http://192.168.126.129:18080`。登录消费者账号，在西安首页问“附近有什么好吃的”。检查门店卡，进入套餐页再问“这个套餐多少钱”。
3. 仅在隔离环境打开交易开关并重启 trade。输入“买第一个”，核对数量、报价与有效期，再输入“算了”。预览和撤回均不应改变订单与库存。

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

## 对话和交易如何衔接

1. 客户端发送当前城市和可选来源。后续提问如“第二家评价怎么样”由会话保存的候选顺序定位，客户端不需要拼接业务指令。
2. `IntentModel` 用上一列表类型和本轮文本抽取意图与参数，连续六位及以上数字会被替换。缺少密钥、模型超时或输出不合法时使用本地规则。替换数字无法覆盖姓名、地址等全部个人信息。
3. `Dialogue` 按允许的操作选择查询。业务服务返回门店、套餐、订单或券摘要，模型不接触数据库凭据，也不能调用确认接口。
4. 购买或取消时生成 `PENDING` 卡片。改量或撤回将旧卡置为 `SUPERSEDED`。服务端按数据库时钟判断 120 秒有效期。提交结果不明时按原 `actionId` 回查，避免新建重复操作。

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

会话空闲约 30 分钟过期，轮次响应缓存 10 分钟，只有上下文版本仍匹配时才能重放，更新通过 Redis 锁和 Lua 完成。登录凭证不放进 URL 和会话缓存。模型仅接收替换长数字后的本轮文字和上一列表类型，不传业务卡片原文。语音会发送给配置的识别服务，播报内容会发送给合成服务。上线前审查数据处理范围和用户授权。

### 最小文字查询示例

在受信任的开发网络中使用独立的演示账号。将以下代码保存为 Python 3 脚本，安装 `requests` 后从终端运行。账号和密码交互输入。脚本只查询西安的门店，完成后关闭助手会话并退出本次登录。

```python
import getpass
import uuid
import requests

base = "http://192.168.126.129:18080/api/v1"
http = requests.Session()

def call(method, path, body=None):
    r = http.request(method, base + path, json=body, timeout=20)
    r.raise_for_status()
    if r.status_code == 204:
        return None
    result = r.json()
    if result["code"] != "OK":
        raise RuntimeError(result["code"])
    return result["data"]

auth = call("POST", "/auth/password-sessions", {
    "phone": input("测试账号手机号：").strip(),
    "password": getpass.getpass("测试账号密码："),
})
http.headers["Authorization"] = "Bearer " + auth["accessToken"]
try:
    session = call("POST", "/voice/sessions", {"cityCode": "610100"})
    path = "/voice/sessions/" + session["sessionId"]
    try:
        reply = call("POST", path + "/turns", {
            "turnId": uuid.uuid4().hex,
            "contextVersion": session["contextVersion"],
            "text": "附近有什么好吃的",
        })
        print(reply["caption"], len(reply["cards"]))
    finally:
        call("DELETE", path)
finally:
    call("DELETE", "/auth/session")
```

未传定位时按城市推荐。若要继续问“第一家评价怎么样”，在关闭会话前沿用 `path`，为新问题生成新的 `turnId`，并取上一轮的 `reply["contextVersion"]`。

## 排查顺序

| 现象 | 检查项 |
|---|---|
| `VOICE_DISABLED` | 创建会话失败时核对 `VOICE_ENABLED`。查询正常但无法出卡时核对交易进程的 `VOICE_ACTIONS_ENABLED` |
| `VOICE_STALE` | 同步会话的 `contextVersion`。会话已关闭或过期时新建会话，交易结果未明时先按原操作编号回查 |
| 可以打字，无法录音 | 确认会话响应的 `audio` 和 `ticket`。有票据时检查握手请求头、来源、代理升级配置和麦克风权限。重连要换新票据 |
| `VOICE_QUOTE_CHANGED` | 重新查看当前套餐和应付金额，请用户核对新卡，不自动提交 |
| 卡片刚生成就过期 | 对比设备时间、响应的 `expiresAt` 和数据库会话时区。数据库判定是最终依据 |
| 签名校验失败或查询套餐报错 | 核对两个目标的签名权限、请求编号与 `traceparent`。开发机只在 voice 关闭 Feign 的自动 Micrometer 注入，详见[验收记录](DEV_VM_129.md) |

## 待复测场景与回退

1. 从首页问“两个人，预算200元吃火锅”，选择合计或人均。按本页实际记录筛选，翻页用“换一批”。门店人均由元转换为分，券价和订单金额已经是分。
2. 问“第二家评价怎么样”“看看套餐”“对比套餐”“买第一个”“改成两份”。旧卡应失效。试说“确认下单”，再说“算了”，均不得生成订单。重新发起并点击卡片，订单应为待支付，支付必须到原订单页手动发起。
3. 改价、售罄、限购、切换用户、过期、并发点击以及断线时核对订单和库存。测试“查待支付订单”“取消第一单”，只允许取消本人待支付订单。在测试环境核对取消与支付竞争时的最终库存和状态。
4. 券包仅显示摘要，快过期为未来七天内。用多门店、已退款、过期和其他账号的券验证过滤。没有定位或麦克风权限时核对城市推荐和文字兜底。
5. 紧急停用先关闭所有交易实例的 VOICE_ACTIONS_ENABLED，保留结果查询和常规订单功能。隐藏入口，再停音频与会话，等旧卡两分钟有效期结束再回退接口。保留表和订单，核对结果未明的操作。仅关闭 VOICE_ENABLED 不会撤销已出卡的提交权限。

## 独立构建和同步

本仓可单独运行 `mvn -B -ntp test` 和 `python scripts/verify_voice_core.py`。对照版本时加 `--compare 另一后端根路径`。清单只涵盖对话源码、共同用例和提示词。审查变更后用 `--refresh 版本号 --source 来源提交号` 更新清单。初次本地实现无提交号，标记为 working-tree。框架、鉴权、交易适配与部署配置分别维护。
