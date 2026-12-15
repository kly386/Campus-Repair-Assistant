-- ============================================================
-- repair-category-detail-patch.sql
-- 标准化故障分类（方案B：一级7类，code唯一，兼容历史数据）
--
-- 适用：已有库从旧4/5类升级到新7类。
-- 原则：
--   1) 不删除旧 category_id，避免历史工单/专长/知识库悬空；
--   2) 用幂等 UPSERT 统一 name/code/description；
--   3) 新增电类故障、土建设施；
--   4) 旧“宿舍电器(OTHER)”规范为“设备与电器(APPLIANCE)”；
--   5) 旧“报修咨询(OTHER)”规范为“其他报修(OTHER, 兜底)”；
--   6) 历史“水电维修”默认归入“水类故障(id=1)”兼容；新单优先选“电类故障(id=6)”。
--
-- 执行前建议备份：
--   mysqldump -uroot -p campus_repair repair_category repair_order worker_specialty knowledge_base diagnosis_session > backup-category-before.sql
-- ============================================================

SET NAMES utf8mb4;

-- 1) 统一已有分类（按 id）
UPDATE `repair_category`
SET `name` = '水类故障',
    `code` = 'WATER',
    `description` = '水龙头/水压/冲水/堵塞/漏水爆管/水表等；兼容历史水电维修中的水类工单',
    `is_self_fix` = 0,
    `is_deleted` = 0
WHERE `id` = 1;

UPDATE `repair_category`
SET `name` = '网络通讯',
    `code` = 'NETWORK',
    `description` = '校园网认证/WiFi/网线/路由交换机/座机/打印机联网等',
    `is_self_fix` = 1,
    `is_deleted` = 0
WHERE `id` = 2;

UPDATE `repair_category`
SET `name` = '门窗家具',
    `code` = 'FURNITURE',
    `description` = '门锁钥匙/门窗玻璃/床桌柜抽屉等',
    `is_self_fix` = 0,
    `is_deleted` = 0
WHERE `id` = 3;

UPDATE `repair_category`
SET `name` = '设备与电器',
    `code` = 'APPLIANCE',
    `description` = '空调/热水器/直饮水机/洗衣机等设备',
    `is_self_fix` = 0,
    `is_deleted` = 0
WHERE `id` = 4;

UPDATE `repair_category`
SET `name` = '其他报修',
    `code` = 'OTHER',
    `description` = '无法归类或咨询类问题（兜底）',
    `is_self_fix` = 1,
    `is_deleted` = 0
WHERE `id` = 5;

-- 2) 新增标准分类（id 不存在时插入）
INSERT INTO `repair_category` (`id`, `name`, `code`, `description`, `is_self_fix`, `is_deleted`)
SELECT 6, '电类故障', 'ELECTRIC', '灯具开关插座/电表/停电跳闸/风扇路灯等', 0, 0
WHERE NOT EXISTS (SELECT 1 FROM `repair_category` WHERE `id` = 6);

INSERT INTO `repair_category` (`id`, `name`, `code`, `description`, `is_self_fix`, `is_deleted`)
SELECT 7, '土建设施', 'CIVIL', '地砖墙面/台盆便器损坏/吊顶公共设施等', 0, 0
WHERE NOT EXISTS (SELECT 1 FROM `repair_category` WHERE `id` = 7);

-- 若历史库缺少 id=4/5（只有4类旧库），补齐
INSERT INTO `repair_category` (`id`, `name`, `code`, `description`, `is_self_fix`, `is_deleted`)
SELECT 4, '设备与电器', 'APPLIANCE', '空调/热水器/直饮水机/洗衣机等设备', 0, 0
WHERE NOT EXISTS (SELECT 1 FROM `repair_category` WHERE `id` = 4);

INSERT INTO `repair_category` (`id`, `name`, `code`, `description`, `is_self_fix`, `is_deleted`)
SELECT 5, '其他报修', 'OTHER', '无法归类或咨询类问题（兜底）', 1, 0
WHERE NOT EXISTS (SELECT 1 FROM `repair_category` WHERE `id` = 5);

-- 3) 兼容旧名称（若库里存在旧名称但 id 不同，统一名称/code；不改 id）
UPDATE `repair_category` SET `code` = 'WATER', `name` = '水类故障', `is_deleted` = 0 WHERE `name` IN ('水电维修', '水电故障', '水类故障') AND `id` <> 6;
UPDATE `repair_category` SET `code` = 'NETWORK', `name` = '网络通讯', `is_deleted` = 0 WHERE `name` IN ('网络故障', '网络通讯');
UPDATE `repair_category` SET `code` = 'FURNITURE', `name` = '门窗家具', `is_deleted` = 0 WHERE `name` IN ('门窗家具', '门窗家具(木工)');
UPDATE `repair_category` SET `code` = 'APPLIANCE', `name` = '设备与电器', `is_deleted` = 0 WHERE `name` IN ('宿舍电器', '设备设施', '设备与电器');
UPDATE `repair_category` SET `code` = 'OTHER', `name` = '其他报修', `is_deleted` = 0 WHERE `name` IN ('报修咨询', '其他报修', '其他');
UPDATE `repair_category` SET `code` = 'ELECTRIC', `name` = '电类故障', `is_deleted` = 0 WHERE `name` IN ('电类故障');
UPDATE `repair_category` SET `code` = 'CIVIL', `name` = '土建设施', `is_deleted` = 0 WHERE `name` IN ('土建类故障', '土建设施', '土建维修');

-- 4) 可选：历史“水电维修”工单默认归水类故障（id=1）已满足，无需改 repair_order.category_id。
--    若你确认某些历史工单应归电类，可手工执行：
--    UPDATE repair_order SET category_id = 6 WHERE id IN (...);

-- 5) 可选：原有“水电维修(1)”专长的师傅补充“电类故障(6)”专长（避免派单漏配）
INSERT INTO `worker_specialty` (`worker_id`, `category_id`)
SELECT ws.`worker_id`, 6
FROM `worker_specialty` ws
WHERE ws.`category_id` = 1
  AND NOT EXISTS (
    SELECT 1 FROM `worker_specialty` x WHERE x.`worker_id` = ws.`worker_id` AND x.`category_id` = 6
  );

-- 6) 校验
SELECT id, name, code, description, is_self_fix, is_deleted FROM repair_category ORDER BY id;
SELECT category_id, COUNT(*) AS cnt FROM repair_order GROUP BY category_id ORDER BY category_id;
SELECT category_id, COUNT(*) AS cnt FROM worker_specialty GROUP BY category_id ORDER BY category_id;
