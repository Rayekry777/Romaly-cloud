-- Only apply after voice_trade_action exists. Earlier pending cards must never become valid.
ALTER TABLE voice_trade_action
  ADD COLUMN assistant_epoch VARCHAR(80) NULL COMMENT '助手服务及会话可用版本，历史卡为空不可提交' AFTER context_version;
