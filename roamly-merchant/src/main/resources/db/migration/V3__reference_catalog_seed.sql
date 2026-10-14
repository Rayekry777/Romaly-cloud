-- Deterministic reference catalog copied from the accepted monolith seed.
-- This initializes a new independent merchant database; it is not an online data migration.

INSERT INTO `city` (`id`,`code`,`name`,`status`,`sort`) VALUES
  (1,'330100','杭州',1,1),
  (2,'630100','西宁',1,2);

INSERT INTO `district` (`id`,`code`,`city_code`,`name`,`center_longitude`,`center_latitude`,`service_radius_km`,`status`,`sort`) VALUES
  (1,'330105','330100','拱墅区',120.149192,30.316078,35.00,1,1),
  (2,'330106','330100','西湖区',120.130000,30.260000,35.00,1,2),
  (3,'330102','330100','上城区',120.170000,30.250000,35.00,1,3),
  (4,'630105','630100','城北区',101.749746,36.742782,35.00,1,1),
  (5,'630102','630100','城东区',101.800000,36.600000,35.00,1,2),
  (6,'630103','630100','城中区',101.780000,36.620000,35.00,1,3);

INSERT INTO `shop_type` (`id`,`name`,`icon`,`sort`,`parent_id`) VALUES
  (1,'美食','/assets/images/category-food.svg',1,NULL),
  (2,'休闲娱乐','/assets/images/category-party.svg',2,NULL),
  (101,'餐厅正餐','/assets/images/category-food.svg',3,1),
  (102,'小吃快餐','/assets/images/category-food.svg',4,1),
  (103,'火锅烧烤','/assets/images/category-food.svg',5,1),
  (104,'奶茶咖啡','/assets/images/category-food.svg',6,1),
  (105,'甜品烘焙','/assets/images/category-food.svg',7,1),
  (106,'其他美食','/assets/images/category-food.svg',8,1),
  (201,'足疗洗浴','/assets/images/category-spa.svg',9,2),
  (202,'KTV酒吧','/assets/images/category-ktv.svg',10,2),
  (203,'桌游棋牌','/assets/images/category-party.svg',11,2),
  (204,'影院电竞','/assets/images/category-party.svg',12,2),
  (205,'密室剧本','/assets/images/category-party.svg',13,2),
  (206,'亲子手作','/assets/images/category-kids.svg',14,2),
  (3,'运动户外','/assets/images/category-fitness.svg',15,2),
  (208,'其他休闲','/assets/images/category-party.svg',16,2);
