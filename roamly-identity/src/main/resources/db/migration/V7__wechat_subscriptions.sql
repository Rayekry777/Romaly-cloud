CREATE TABLE subscription_channel (
  app varchar(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  topic varchar(16) NOT NULL,
  template varchar(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
  enabled boolean NOT NULL DEFAULT false,
  synced timestamp NULL,
  PRIMARY KEY(app,topic)
);
CREATE TABLE subscription_grant (
  app varchar(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  topic varchar(16) NOT NULL,
  user_id bigint unsigned NOT NULL,
  template varchar(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  state varchar(16) NOT NULL,
  accepted_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  checked_at timestamp NULL,
  PRIMARY KEY(app,topic,user_id),
  KEY ix_poll(app,state,checked_at)
);
CREATE TABLE subscription_log (
  id bigint unsigned AUTO_INCREMENT PRIMARY KEY,
  app varchar(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  topic varchar(16) NOT NULL,
  user_id bigint unsigned NULL,
  admin_id bigint unsigned NULL,
  event_ref varchar(128) NULL,
  outcome varchar(30) NOT NULL,
  api_code int NULL,
  created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_send(app,topic,user_id,event_ref),
  KEY ix_recent(app,id)
);
