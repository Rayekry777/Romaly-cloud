-- 点评逻辑删除需要显式清空正文；保留唯一键和历史消费券快照。
ALTER TABLE `shop_review`
  MODIFY COLUMN `content` varchar(2000) NULL COMMENT '点评正文；逻辑删除后清空';
