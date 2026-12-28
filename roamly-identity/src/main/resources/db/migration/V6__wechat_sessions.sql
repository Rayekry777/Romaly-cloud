ALTER TABLE `user` MODIFY phone varchar(11) NULL, MODIFY password_hash varchar(100) NULL;
CREATE TABLE IF NOT EXISTS user_wechat_identity (
    app_id varchar(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    openid varchar(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id bigint UNSIGNED NULL,
    status varchar(16) NOT NULL DEFAULT 'ACTIVE',
    created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_login timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(app_id,openid),
    UNIQUE KEY uk_wx_user(app_id,user_id)
) COMMENT='当前小程序微信身份';
