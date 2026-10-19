# Content服务对齐记录

本文记录阶段11的边界、业务基线和验收状态。运行时OpenAPI是HTTP契约真源，`roamly-content`的Flyway历史是数据结构真源。

动态详情子项当前为“开发中”。该接口公开匿名读取正常动态，content组装自有事实，并通过identity、platform和merchant三个最小内部接口读取作者、媒体与门店摘要；不改变表结构，不在数据库事务内执行远程调用。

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
| GET | `/v1/posts/{postId}` | 公开；携带Bearer时必须有效 | `Result<PostDetailVO>` | 开发中 |

## 点赞规则

1. 只有`status=0`的动态可操作或查询；缺失、隐藏和删除统一返回`POST_NOT_FOUND`。
2. 点赞依靠`post_id,user_id`唯一键幂等；只有首次写入关系才增加`liked_count`。
3. 取消点赞只有真实删除关系时才减少计数，计数不得为负；重复取消仍返回204。
4. 关系和计数在同一个本地事务提交；动态并发变为不可见时返回`POST_STATUS_CONFLICT`并回滚关系变化。
5. 点赞列表按`create_time,id`升序分页，`page>=1`且`1<=size<=100`。
6. 用户摘要读取失败时明确失败；identity确认用户已不存在时保留单体的`已注销用户`占位。

评论点赞和取消点赞也使用204幂等结果。identity会话在事务外校验，content在本地事务内锁定评论；隐藏评论返回`COMMENT_NOT_FOUND`，逻辑删除评论返回`COMMENT_STATUS_CONFLICT`，关系与`liked_count`原子更新。VM以`97ef766`完成并发唯一关系、计数、重复取消、状态、identity故障及镜像回退恢复验收，本能力标记“已实现”。

## 验收状态

本地控制器和服务测试覆盖两类点赞、评论主流程与动态删除的响应、ID与分页校验、唯一关系幂等、计数失败回滚、状态、作者权限、列表顺序、层级、删除占位和已注销用户占位。VM最新`3d5ed03`验证真实MySQL、Gateway与Nacos、19项实际OpenAPI、identity停机与恢复、动态删除状态、历史关系和计数、评论游标、夹具清理及上一`3061e7f`镜像回退恢复；content容器保持只读根文件系统，仅Gateway发布18080。恢复后Gateway→content→identity链路包含3个服务和10个Span，七个Prometheus目标全部UP，敏感追踪属性和五个相关组件运行错误均为零。platform动态媒体摘要前置也已单独完成VM验收。两类点赞、评论主流程和动态删除均标记“已实现”；动态发布、更新、详情、列表、媒体和Feed仍未实现。

评论主流程当前状态为“已实现”。实现保持单体的HOT/LATEST游标、根评论前两条回复预览、删除根评论占位、回复升序分页、作者删除权限以及`post.comment_count`、根评论`reply_count/author_replied`原子更新；identity会话和受控摘要读取位于content本地事务之外。本子项不新增表或迁移。

本地实现包含5个接口、DTO/VO、Mapper条件更新和统一400请求体校验。根评论创建在一个content本地事务内写评论并增加动态评论数；回复创建锁定直接目标、根评论和动态后写入层级关系，并同步更新根回复数、动态评论数和作者参与标识；删除只允许作者且只追加逻辑状态变化，重复删除成功。公开查询保留HOT/LATEST游标、同分值偏移、两条升序回复预览、已删除根评论占位、当前用户点赞与可删除标识。content 38项测试和VM 49项检查通过，实际OpenAPI、真实MySQL、identity故障、回滚恢复、Trace、监控、日志与端口隔离均已验收，本子项标记“已实现”。

动态删除以条件SQL把正常动态更新为`status=2`。identity会话读取位于本地事务之前，事务内以`FOR UPDATE`锁定动态并校验作者；未授权、不可见、重复删除和状态冲突保持单体错误语义。content 44项测试和VM 55项检查通过，实际OpenAPI、历史关系保留、identity故障无写入、回滚恢复、Trace、监控、日志与端口隔离均已验收，本子项标记“已实现”。

动态详情只允许`status=0`，并返回完整正文、历史分区、按`sort,id`排序的有效媒体、可选门店、计数和当前用户标记。已注销作者使用`已注销用户`占位，缺失媒体跳过，缺失门店为空，停用分区和关闭门店仍显示历史摘要。作者本人不查询自关注且可编辑/删除；匿名全部当前用户标记为false。源码和本地测试已加入，VM、故障关闭和实际OpenAPI尚待验收，因此保持“开发中”。
