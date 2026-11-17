-- Business structure from monolith 61530c8. No seed data, DROP or cross-database SQL.
-- Each service must execute this migration using its own database account.

CREATE TABLE `admin_user` (
  `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '管理员ID',
  `username` varchar(32) NOT NULL COMMENT '不可变登录名，统一小写',
  `password_hash` varchar(100) NOT NULL COMMENT 'BCrypt密码摘要',
  `display_name` varchar(64) NOT NULL COMMENT '管理员显示名',
  `role` varchar(32) NOT NULL COMMENT '固定角色：PLATFORM_ADMIN平台超级管理员、MERCHANT_REVIEWER商户审核员、FINANCE财务管理员、CUSTOMER_SERVICE客服',
  `status` varchar(16) NOT NULL DEFAULT 'ACTIVE' COMMENT '账号状态：ACTIVE已启用、DISABLED已停用',
  `force_password_change` tinyint UNSIGNED NOT NULL DEFAULT 1 COMMENT '是否必须修改初始或重置密码：0否、1是',
  `last_login_time` timestamp NULL DEFAULT NULL COMMENT '最近登录时间',
  `created_by` bigint UNSIGNED NULL DEFAULT NULL COMMENT '创建管理员ID，逻辑关联admin_user.id',
  `version` int UNSIGNED NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE INDEX `uk_admin_user_username` (`username`),
  INDEX `idx_admin_user_role_status` (`role`, `status`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台管理员账号';

CREATE TABLE `user` (
  `id` bigint(20) UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `phone` varchar(11) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL COMMENT '手机号码',
  `password_hash` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL COMMENT 'BCrypt密码摘要',
  `nick_name` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL COMMENT '昵称，注册时默认生成',
  `icon` varchar(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT '' COMMENT '头像相对路径',
  `avatar_media_id` bigint UNSIGNED NULL DEFAULT NULL COMMENT '当前头像媒体资产ID，逻辑关联media_asset.id',
  `nickname_updated_at` timestamp NULL DEFAULT NULL COMMENT '最近一次用户主动修改昵称时间',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_user_phone`(`phone`) USING BTREE,
  UNIQUE INDEX `uk_user_avatar_media` (`avatar_media_id`) USING BTREE
) ENGINE=InnoDB AUTO_INCREMENT = 1010 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_general_ci ROW_FORMAT = Compact;

CREATE TABLE `user_profile` (
  `user_id` bigint(20) UNSIGNED NOT NULL COMMENT '用户ID，逻辑关联user.id',
  `gender` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'UNDISCLOSED' COMMENT '性别：UNDISCLOSED保密、MALE男、FEMALE女',
  `birthday` date NULL DEFAULT NULL COMMENT '生日',
  `current_city_code` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '330100' COMMENT '内部当前城市偏好，不对外展示',
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`user_id`) USING BTREE,
  INDEX `idx_user_profile_city` (`current_city_code`, `user_id`) USING BTREE,
  CONSTRAINT `chk_user_profile_gender` CHECK (`gender` IN ('UNDISCLOSED','MALE','FEMALE'))
) ENGINE=InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '消费者私有资料与内部偏好' ROW_FORMAT = Compact;

