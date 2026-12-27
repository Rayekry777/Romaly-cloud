-- 仅供三城精品开发数据使用。须先导入种子并完成 product_dining_fact 迁移。
-- 仅新增匹配指定门店、套餐标题及模拟标记的记录。重复运行保留已有资料，演示数据不填核验时间。
INSERT INTO product_dining_fact
    (product_id, min_people, max_people, spice_level, serving_temperature, source, verified_at)
SELECT p.id, demo.people, demo.people, demo.spice_level, demo.serving_temperature,
       '三城套餐演示：人数按标题，辣度、温度为模拟设定', NULL
FROM voucher_product p
JOIN (
    SELECT 57000 AS product_id, 5701 AS shop_id, '宋嫂鱼羹与西湖醋鱼 · 双人套餐' AS title, 2 AS people, 'NONE' AS spice_level, 'HOT' AS serving_temperature
    UNION ALL
    SELECT 57005, 5702, '龙井虾仁与茶香鸡 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57010, 5703, '东坡肉与笋干老鸭煲 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57015, 5704, '片儿川与虾爆鳝面 · 单人体验', 1, 'NONE', 'HOT'
    UNION ALL
    SELECT 57020, 5705, '鲜肉小笼与猫耳朵 · 单人体验', 1, 'NONE', 'HOT'
    UNION ALL
    SELECT 57025, 5706, '炭烤牛五花与蒜香口蘑 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57030, 5707, '台式麻辣锅与手打虾滑 · 双人套餐', 2, 'SPICY', 'HOT'
    UNION ALL
    SELECT 57045, 5710, '定胜糕与桂花酥 · 单人体验', 1, 'NONE', 'AMBIENT'
    UNION ALL
    SELECT 57050, 5711, '明前龙井与西湖藕粉 · 单人体验', 1, 'NONE', 'HOT'
    UNION ALL
    SELECT 57095, 5720, '手抓羊肉与青稞饼 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57100, 5721, '糊牛肉与三烧 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57105, 5722, '退骨牛肉与熬茶 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57110, 5723, '尕面片与炕锅羊肉 · 单人体验', 1, 'NONE', 'HOT'
    UNION ALL
    SELECT 57115, 5724, '麻辣烫与酿皮 · 单人体验', 1, 'SPICY', 'MIXED'
    UNION ALL
    SELECT 57120, 5725, '青海土火锅与炸洋芋 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57125, 5726, '烤羊肉串与烤筋皮 · 双人套餐', 2, 'MILD', 'HOT'
    UNION ALL
    SELECT 57130, 5727, '牦牛奶咖与青稞曲奇 · 单人体验', 1, 'NONE', 'HOT'
    UNION ALL
    SELECT 57135, 5728, '西北盖碗茶与枣泥茶点 · 单人体验', 1, 'NONE', 'HOT'
    UNION ALL
    SELECT 57140, 5729, '动物奶油蛋糕与黄油小卷 · 单人体验', 1, 'NONE', 'AMBIENT'
    UNION ALL
    SELECT 57145, 5730, '青海老酸奶与醪糟 · 单人体验', 1, 'NONE', 'COLD'
    UNION ALL
    SELECT 57190, 5739, '羊肉泡馍与糖蒜 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57195, 5740, '葫芦鸡与金线油塔 · 双人套餐', 2, 'NONE', 'HOT'
    UNION ALL
    SELECT 57200, 5741, '饺子宴与酸汤水饺 · 双人套餐', 2, 'MILD', 'HOT'
    UNION ALL
    SELECT 57205, 5742, '牛肉灌汤包与八宝稀饭 · 单人体验', 1, 'NONE', 'HOT'
    UNION ALL
    SELECT 57210, 5743, '秘制凉皮与腊汁肉夹馍 · 单人体验', 1, 'MILD', 'MIXED'
    UNION ALL
    SELECT 57215, 5744, '炭火烤肉与烤饼 · 双人套餐', 2, 'MILD', 'HOT'
    UNION ALL
    SELECT 57220, 5745, '清真涮肉与酸辣蘸水 · 双人套餐', 2, 'SPICY', 'HOT'
    UNION ALL
    SELECT 57225, 5746, '桂花乌龙与茉莉奶茶 · 单人体验', 1, 'NONE', 'COLD'
    UNION ALL
    SELECT 57230, 5747, '生椰拿铁与美式咖啡 · 单人体验', 1, 'NONE', 'COLD'
    UNION ALL
    SELECT 57235, 5748, '水晶饼与绿豆糕 · 单人体验', 1, 'NONE', 'AMBIENT'
    UNION ALL
    SELECT 57240, 5749, '蜂蜜凉粽与桂花甜食 · 单人体验', 1, 'NONE', 'COLD'
) demo ON p.id = demo.product_id AND p.shop_id = demo.shop_id AND p.title = demo.title
LEFT JOIN product_dining_fact existing ON existing.product_id = p.id
WHERE p.product_type = 'PACKAGE' AND p.sub_title LIKE '模拟体验 · %' AND existing.product_id IS NULL;
