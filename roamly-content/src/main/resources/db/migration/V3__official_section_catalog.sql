-- Stable platform dictionary aligned with monolith seed-dev.sql at 61530c8.
-- This migration is forward-only and never updates existing business rows.
INSERT INTO content_section
    (id, code, name, description, allow_shop_visit, status, sort)
VALUES
    (1, 'ROAM_DAILY', '漫游日常', '记录日常生活与城市漫游', 0, 1, 1),
    (2, 'FOOD_DISCOVERY', '美食探店', '分享餐厅、小吃与本地美食体验', 1, 1, 10),
    (3, 'COFFEE_DESSERT', '咖啡甜品', '分享咖啡馆、烘焙与甜品体验', 1, 1, 20),
    (4, 'WEEKEND_ESCAPE', '周末去哪', '发现周末游玩和城市休闲去处', 1, 1, 30),
    (5, 'VALUE_DEALS', '省钱团购', '发现值得购买的本地团购', 1, 1, 40);
