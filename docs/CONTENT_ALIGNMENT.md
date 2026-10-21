# Content服务对齐记录

本文记录阶段11的边界、业务基线和验收状态。运行时OpenAPI是HTTP契约真源，`roamly-content`的Flyway历史是数据结构真源。

动态详情与分区动态列表子项当前均为“已实现”。列表保持单体排序、游标、城市和卡片规则，并已通过真实VM、故障注入与跨版本回滚恢复。

## 服务边界

- content唯一写入`content_section`、`section_follow`、`post`、`post_media`、`post_like`、`post_comment`、`post_comment_like`和`follow`。
- identity通过签名内部接口提供消费者会话与`id/nickName/icon`摘要；content不读取identity数据库，也不传播外部Bearer用于摘要查询。
- 动态详情通过专用签名身份调用platform媒体摘要和merchant门店摘要；两项前置能力均已完成VM验收，只返回详情所需最小字段。
- identity提供当前消费者会话和作者摘要；外部Bearer不会传播给platform或merchant。
- 远程调用不进入content本地事务。帖子可见状态、点赞关系和冗余计数由content数据库权威判断。

## 已实现能力

分区目录、分区关注、用户关注和动态点赞已完成本地及VM验收。动态点赞公开契约为：

| 方法 | 路径 | 认证 | 成功结果 | 当前状态 |
|---|---|---|---|---|
| PUT | `/v1/posts/{postId}/like` | 消费者Bearer | 204 | 已实现 |
| DELETE | `/v1/posts/{postId}/like` | 消费者Bearer | 204 | 已实现 |
| GET | `/v1/posts/{postId}/likes` | 公开；携带Bearer时必须有效 | `Result<PageResult<UserVO>>` | 已实现 |
| GET | `/v1/posts/{postId}/comments` | 公开；携带Bearer时必须有效 | `Result<CursorPageResult<CommentThreadVO>>` | 已实现 |
| POST | `/v1/posts/{postId}/comments` | 消费者Bearer | 201与`Result<CommentVO>` | 已实现 |
| GET | `/v1/comments/{commentId}/replies` | 公开；携带Bearer时必须有效 | `Result<CursorPageResult<CommentVO>>` | 已实现 |
| POST | `/v1/comments/{commentId}/replies` | 消费者Bearer | 201与`Result<CommentVO>` | 已实现 |
| DELETE | `/v1/comments/{commentId}` | 消费者Bearer且仅作者 | 204 | 已实现 |
| DELETE | `/v1/posts/{postId}` | 消费者Bearer且仅作者 | 204 | 已实现 |
| GET | `/v1/posts/{postId}` | 公开；携带Bearer时必须有效 | `Result<PostDetailVO>` | 已实现 |

## 点赞规则

1. 只有`status=0`的动态可操作或查询；缺失、隐藏和删除统一返回`POST_NOT_FOUND`。
2. 点赞依靠`post_id,user_id`唯一键幂等；只有首次写入关系才增加`liked_count`。
3. 取消点赞只有真实删除关系时才减少计数，计数不得为负；重复取消仍返回204。
4. 关系和计数在同一个本地事务提交；动态并发变为不可见时返回`POST_STATUS_CONFLICT`并回滚关系变化。
5. 点赞列表按`create_time,id`升序分页，`page>=1`且`1<=size<=100`。
6. 用户摘要读取失败时明确失败；identity确认用户已不存在时保留单体的`已注销用户`占位。

评论点赞和取消点赞也使用204幂等结果。identity会话在事务外校验，content在本地事务内锁定评论；隐藏评论返回`COMMENT_NOT_FOUND`，逻辑删除评论返回`COMMENT_STATUS_CONFLICT`，关系与`liked_count`原子更新。VM以`97ef766`完成并发唯一关系、计数、重复取消、状态、identity故障及镜像回退恢复验收，本能力标记“已实现”。

## 验收状态

本地控制器和服务测试已覆盖两类关注与点赞、评论主流程、动态发布、删除、详情、完整更新、分区、用户和门店列表及两类Feed。VM最新`561421f`完成124项检查，覆盖28项实际OpenAPI、真实四库、跨服务故障关闭、媒体恢复、夹具清理及跨版本回滚恢复；content容器保持只读根文件系统，仅Gateway发布18080。详情链路已验证Gateway、content、identity、platform和merchant五服务Trace。阶段11所有content公开操作均标记“已实现”。

评论主流程当前状态为“已实现”。实现保持单体的HOT/LATEST游标、根评论前两条回复预览、删除根评论占位、回复升序分页、作者删除权限以及`post.comment_count`、根评论`reply_count/author_replied`原子更新；identity会话和受控摘要读取位于content本地事务之外。本子项不新增表或迁移。

本地实现包含5个接口、DTO/VO、Mapper条件更新和统一400请求体校验。根评论创建在一个content本地事务内写评论并增加动态评论数；回复创建锁定直接目标、根评论和动态后写入层级关系，并同步更新根回复数、动态评论数和作者参与标识；删除只允许作者且只追加逻辑状态变化，重复删除成功。公开查询保留HOT/LATEST游标、同分值偏移、两条升序回复预览、已删除根评论占位、当前用户点赞与可删除标识。content 38项测试和VM 49项检查通过，实际OpenAPI、真实MySQL、identity故障、回滚恢复、Trace、监控、日志与端口隔离均已验收，本子项标记“已实现”。

## 分区动态列表（已实现）

`GET /v1/sections/{sectionId}/posts`保持单体的公开可选认证契约。`ROAM_DAILY`必须提交有效城市，其他分区城市可选；候选集只含正常动态。`LATEST`按上海时区发布时间倒序，`HOT`使用发布时间小时、点赞数和评论数的固定整数分值，两种排序都以同分值offset避免游标边界重复或遗漏。

卡片在content事务外组装：identity提供作者摘要，platform一次读取本页媒体摘要，content自有表提供点赞、用户关注、分区关注和热门根评论；缺失作者使用注销占位，缺失媒体跳过。城市由merchant专用`content-availability`接口校验，使用`merchant.city.content-read`最小范围，未知或停用城市保持`404/CITY_NOT_FOUND`，不复用具有默认城市回退语义的发帖位置接口。源码不新增迁移或依赖，本地infrastructure 32项（7项环境跳过）、clients 23项、merchant 141项、content 60项测试零失败。

VM以`bb48e9b`完成94项content整体检查，其中列表专项11项覆盖实际OpenAPI、四库卡片、LATEST/HOT、同值游标offset、Unicode预览、有序媒体、热门评论、登录视角、400/404、merchant/identity/platform中断恢复和夹具清理。content回退`8511388`并恢复当前镜像、merchant回退`3cf503f`并恢复当前镜像均通过，恢复后列表继续返回200；仅Gateway发布18080。本子项标记“已实现”。

## 用户动态列表（已实现）

`GET /v1/users/{userId}/posts`公开可选认证，`GET /v1/users/me/posts`要求消费者登录；两者均保持单体的页码分页、`create_time,id`倒序、只显示正常动态、字符串ID和完整卡片。identity权威校验目标用户与会话，content批量读取本页跨分区、媒体、点赞、关注、分区关注和热门评论事实，platform提供媒体摘要。无远程调用进入本地事务，无新增Flyway或依赖。本地content 63项通过。

VM镜像`27b2d7a`完成104项整体及10项用户列表专项检查，实际OpenAPI为25项。匿名、登录访客和当前用户视角、两页稳定顺序、删除状态过滤、跨分区卡片、媒体与关注标记、参数及用户错误、identity/platform故障恢复和三库清理均通过；回退`bb48e9b`确认新路由不存在，恢复当前镜像后健康与端口隔离通过。本子项标记“已实现”。

## 门店动态列表（已实现）

`GET /v1/shops/{shopId}/posts`公开可选认证，保持单体的活动门店校验、探店标记和正常状态过滤、时间游标、同值offset、字符串ID及完整卡片。content调用merchant新增的`content-availability`最小接口执行权威状态判断，接口只返回门店ID；原`content-summary`继续允许停用门店用于历史详情。外部Bearer不进入内部调用，merchant故障不降级为成功。

本地infrastructure 32项（7项环境跳过）、clients 24项、merchant 143项及content 66项通过。无DDL、依赖和消息变化。merchant`0593884`通过11项内容权威检查；content`711b045`通过114项整体及10项门店列表专项检查，实际OpenAPI为26项。活动/停用状态、探店过滤、同时间游标、登录卡片、错误语义、三个下游故障恢复、四库清理及回退`27b2d7a`后恢复均通过，本子项标记“已实现”。

## 推荐与关注Feed（已实现）

推荐流按`city_code`硬过滤正常动态，以`liked_count*1000 + comment_count*2000 + createHour`计算基础热度；完整真实坐标由merchant解析，命中区县后以120倍整数缩放，其他同城动态以100倍缩放，保持单体排序和游标可复算。只有经纬度同时存在时才采用坐标结果，缺少任一坐标时继续使用请求城市且不应用区县加权。公开请求可匿名，携带的消费者会话必须有效。

关注流要求消费者登录，并用content的`follow(user_id,follow_user_id)`事实筛选所关注作者的`status=0`动态，按`create_time,id`倒序。两条流均在查询后批量组装作者、分区、媒体、点赞、关注、分区关注和热门评论，不写投影或业务事实。本地content 73项测试和VM 124项整体检查通过；Feed专项10项、28项实际OpenAPI、三类下游中断恢复、三库清理、上一镜像回滚及当前恢复均完成，本能力标记“已实现”。

动态删除以条件SQL把正常动态更新为`status=2`。identity会话读取位于本地事务之前，事务内以`FOR UPDATE`锁定动态并校验作者；未授权、不可见、重复删除和状态冲突保持单体错误语义。content 44项测试和VM 55项检查通过，实际OpenAPI、历史关系保留、identity故障无写入、回滚恢复、Trace、监控、日志与端口隔离均已验收，本子项标记“已实现”。

动态详情只允许`status=0`，并返回完整正文、历史分区、按`sort,id`排序的有效媒体、可选门店、计数和当前用户标记。已注销作者使用`已注销用户`占位，缺失媒体跳过，缺失门店为空，停用分区和关闭门店仍显示历史摘要。作者本人不查询自关注且可编辑/删除；匿名全部当前用户标记为false。源码、本地测试、实际OpenAPI、真实四库、故障关闭、回滚恢复与五服务链路均已验收，本子项标记“已实现”。


## 动态更新（已实现）

`PUT /v1/posts/{postId}`保持单体的完整替换语义：正文去除首尾空白且不能为空，空白标题保存为NULL，媒体最多9个且保持请求顺序；普通动态不得提交分区或门店，使用`ROAM_DAILY`与消费者当前城市，可选完整坐标由merchant解析；探店动态要求开放且允许探店的分区，以及merchant确认的活动门店、有效城市和区县。只有正常动态作者可更新。

跨服务媒体不进入content事务。platform先以稳定operationId准备目标集合，content再在单库短事务内锁定动态、替换`post`和`post_media`、追加`PostChanged` Outbox，最后确认platform并记录回执。本地事务失败会回滚准备；本地提交后响应中断时，相同请求读取原eventId和operationId继续确认，不重复写动态事实。identity当前城市、merchant位置与platform媒体各使用独立最小范围，外部Bearer只用于identity会话。

VM最终镜像`cda9180`通过实际21项OpenAPI和76项整体检查；本切片10项覆盖作者权限、参数校验、普通与探店完整替换、权威城市区县、真实POST媒体绑定、准备后本地已提交窗口恢复、旧媒体删除、platform停机503且content事实不变、业务错误和四库清理。上一`c586b52`镜像回退及当前恢复通过，重启后四个参与服务健康且仅Gateway公开18080。本子项标记“已实现”；后台无人值守恢复仍属于阶段20。

## 动态发布（已实现）

`POST /v1/posts`保持单体公开契约：消费者认证，成功返回201和字符串`IdVO`，请求不新增幂等键。普通动态必须使用启用的`ROAM_DAILY`分区和identity当前城市；探店动态必须提交允许探店的启用分区及merchant权威活动门店。标题去除首尾空白并把空白归一为`null`，正文去除首尾空白，媒体ID最多9个、保持顺序且不得重复。

content先生成全局Long动态ID，再调用platform准备临时POST媒体；content本地短事务写`post`、有序`post_media`和`PostChanged(action=CREATED)` Outbox；本地提交后确认platform媒体。位置和媒体准备失败时不创建动态，本地事务失败时回滚platform准备。关注流投递改由已提交事件承担，仍不得反向影响发布成功结果。

VM最终镜像`8511388`通过实际22项OpenAPI和84项整体检查；本切片8项覆盖鉴权与校验、普通发布、探店权威位置、全局Long ID、创建Outbox、媒体确认回执、重复与越权媒体、有序绑定、platform停机无content事实和四库清理。上一`31eb7f6`镜像回滚及当前恢复、只读容器和唯一18080端口通过。本子项标记“已实现”；后台无人值守媒体确认恢复及发布专项Trace仍属于阶段20。
