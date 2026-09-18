-- Business structure from monolith 61530c8. No seed data, DROP or cross-database SQL.
-- Each service must execute this migration using its own database account.

CREATE TABLE `content_section` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `code` varchar(32) NOT NULL COMMENT '稳定分区编码',
  `name` varchar(32) NOT NULL COMMENT '分区名称',
  `description` varchar(255) NULL DEFAULT NULL COMMENT '分区说明',
  `icon` varchar(255) NULL DEFAULT NULL COMMENT '图标相对路径',
  `cover` varchar(255) NULL DEFAULT NULL COMMENT '封面相对路径',
  `allow_shop_visit` tinyint UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否允许探店：0否，1是',
  `status` tinyint UNSIGNED NOT NULL DEFAULT 1 COMMENT '状态：0停用，1启用',
  `sort` int UNSIGNED NOT NULL DEFAULT 0 COMMENT '展示顺序',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_section_code` (`code`) USING BTREE,
  INDEX `idx_section_status_sort` (`status`, `sort`, `id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '官方内容分区' ROW_FORMAT = Dynamic;

CREATE TABLE `section_follow` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint UNSIGNED NOT NULL COMMENT '用户ID，逻辑关联user.id',
  `section_id` bigint UNSIGNED NOT NULL COMMENT '分区ID，逻辑关联content_section.id',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_section_follow_user_section` (`user_id`, `section_id`) USING BTREE,
  INDEX `idx_section_follow_section_time` (`section_id`, `create_time`, `id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '用户关注分区关系' ROW_FORMAT = Dynamic;

CREATE TABLE `post` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint UNSIGNED NOT NULL COMMENT '发布用户ID，逻辑关联user.id',
  `section_id` bigint UNSIGNED NOT NULL COMMENT '分区ID，逻辑关联content_section.id',
  `shop_visit` tinyint UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否探店：0否，1是',
  `shop_id` bigint UNSIGNED NULL DEFAULT NULL COMMENT '商户ID，逻辑关联shop.id；普通动态为空',
  `city_code` varchar(16) NOT NULL COMMENT '城市编码，逻辑关联city.code',
  `district_code` varchar(16) NULL COMMENT '区县编码，逻辑关联行政区字典',
  `location_geohash` varchar(12) NULL COMMENT '动态发布位置的粗粒度 GeoHash，不保存精确用户坐标',
  `location_label` varchar(128) NULL COMMENT '动态发布位置展示名称',
  `title` varchar(120) NULL DEFAULT NULL COMMENT '可选标题',
  `content` varchar(5000) NOT NULL COMMENT '动态正文',
  `liked_count` int UNSIGNED NOT NULL DEFAULT 0 COMMENT '点赞数量冗余值',
  `comment_count` int UNSIGNED NOT NULL DEFAULT 0 COMMENT '评论数量冗余值',
  `status` tinyint UNSIGNED NOT NULL DEFAULT 0 COMMENT '状态：0正常，1隐藏，2已删除',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  INDEX `idx_post_section_status_time` (`section_id`, `status`, `create_time`, `id`) USING BTREE,
  INDEX `idx_post_user_status_time` (`user_id`, `status`, `create_time`, `id`) USING BTREE,
  INDEX `idx_post_shop_status_time` (`shop_id`, `status`, `create_time`, `id`) USING BTREE,
  INDEX `idx_post_city_status_time` (`city_code`, `status`, `create_time`, `id`) USING BTREE,
  INDEX `idx_post_city_district_status_time` (`city_code`, `district_code`, `status`, `create_time`, `id`) USING BTREE,
  INDEX `idx_post_city_geohash_status_time` (`city_code`, `location_geohash`, `status`, `create_time`, `id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '统一社区动态' ROW_FORMAT = Dynamic;

CREATE TABLE `post_media` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `post_id` bigint UNSIGNED NOT NULL COMMENT '动态ID，逻辑关联post.id',
  `media_asset_id` bigint UNSIGNED NOT NULL COMMENT '媒体资产ID，逻辑关联media_asset.id',
  `sort` tinyint UNSIGNED NOT NULL COMMENT '动态内展示顺序，从0开始',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_post_media_sort` (`post_id`, `sort`) USING BTREE,
  UNIQUE INDEX `uk_post_media_asset` (`media_asset_id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '动态媒体关系' ROW_FORMAT = Dynamic;

CREATE TABLE `post_like` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `post_id` bigint UNSIGNED NOT NULL COMMENT '动态ID，逻辑关联post.id',
  `user_id` bigint UNSIGNED NOT NULL COMMENT '点赞用户ID，逻辑关联user.id',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_post_like_post_user` (`post_id`, `user_id`) USING BTREE,
  INDEX `idx_post_like_user_time` (`user_id`, `create_time`, `id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '动态点赞事实' ROW_FORMAT = Dynamic;

CREATE TABLE `post_comment` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `post_id` bigint UNSIGNED NOT NULL COMMENT '动态ID，逻辑关联post.id',
  `user_id` bigint UNSIGNED NOT NULL COMMENT '评论用户ID，逻辑关联user.id',
  `root_id` bigint UNSIGNED NULL DEFAULT NULL COMMENT '所属根评论ID；根评论为空',
  `parent_id` bigint UNSIGNED NULL DEFAULT NULL COMMENT '直接回复目标评论ID；根评论为空',
  `reply_to_user_id` bigint UNSIGNED NULL DEFAULT NULL COMMENT '被回复用户ID；根评论为空',
  `content` varchar(1000) NULL DEFAULT NULL COMMENT '评论正文；删除后清空',
  `liked_count` int UNSIGNED NOT NULL DEFAULT 0 COMMENT '点赞数量冗余值',
  `reply_count` int UNSIGNED NOT NULL DEFAULT 0 COMMENT '有效回复数量；仅根评论使用',
  `author_replied` tinyint UNSIGNED NOT NULL DEFAULT 0 COMMENT '动态作者是否存在有效回复；仅根评论使用',
  `status` tinyint UNSIGNED NOT NULL DEFAULT 0 COMMENT '状态：0正常，1已删除，2审核隐藏',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  INDEX `idx_comment_post_root_time` (`post_id`, `root_id`, `status`, `create_time`, `id`) USING BTREE,
  INDEX `idx_comment_root_status_time` (`root_id`, `status`, `create_time`, `id`) USING BTREE,
  INDEX `idx_comment_parent_status` (`parent_id`, `status`, `id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '动态评论与追加回复' ROW_FORMAT = Dynamic;

CREATE TABLE `post_comment_like` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `comment_id` bigint UNSIGNED NOT NULL COMMENT '评论ID，逻辑关联post_comment.id',
  `user_id` bigint UNSIGNED NOT NULL COMMENT '点赞用户ID，逻辑关联user.id',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '点赞时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_comment_like_comment_user` (`comment_id`, `user_id`) USING BTREE,
  INDEX `idx_comment_like_user_time` (`user_id`, `create_time`, `id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '动态评论点赞事实' ROW_FORMAT = Dynamic;

CREATE TABLE `follow` (
  `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint(20) UNSIGNED NOT NULL COMMENT '用户id',
  `follow_user_id` bigint(20) UNSIGNED NOT NULL COMMENT '关联的用户id',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_follow_user_target` (`user_id`, `follow_user_id`) USING BTREE,
  INDEX `idx_follow_target_user` (`follow_user_id`, `user_id`) USING BTREE
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_general_ci ROW_FORMAT = Compact;

