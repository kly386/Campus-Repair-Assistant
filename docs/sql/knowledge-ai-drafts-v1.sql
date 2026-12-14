-- AI-generated course-project drafts for campus repair knowledge.
-- These rows are deliberately PENDING and are excluded from student retrieval
-- until an administrator reviews and approves them. Do not treat them as school SOPs.
-- Prerequisites: docs/sql/diagnosis-setup.sql and docs/sql/knowledge-upgrade-v2.sql.
-- Run with: mysql --default-character-set=utf8mb4 -D campus_repair < this-file

USE `campus_repair`;
SET NAMES utf8mb4;

DROP TEMPORARY TABLE IF EXISTS `tmp_ai_kb_draft`;
DROP TEMPORARY TABLE IF EXISTS `tmp_ai_step_draft`;

CREATE TEMPORARY TABLE `tmp_ai_kb_draft` (
  `draft_key` VARCHAR(40) NOT NULL PRIMARY KEY,
  `title` VARCHAR(100) NOT NULL,
  `keyword` VARCHAR(100) NOT NULL,
  `question` VARCHAR(255) NOT NULL,
  `answer` TEXT NOT NULL,
  `category_id` BIGINT UNSIGNED NOT NULL,
  `equipment_type` VARCHAR(50) NOT NULL,
  `fault_type` VARCHAR(80) NOT NULL,
  `symptom` TEXT NOT NULL,
  `synonyms` JSON NOT NULL,
  `possible_causes` JSON NOT NULL,
  `safety_level` VARCHAR(20) NOT NULL,
  `self_check_allowed` TINYINT(1) NOT NULL,
  `report_condition` TEXT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TEMPORARY TABLE `tmp_ai_step_draft` (
  `draft_key` VARCHAR(40) NOT NULL,
  `step_order` INT UNSIGNED NOT NULL,
  `instruction` TEXT NOT NULL,
  `success_criteria` TEXT NOT NULL,
  `risk_level` VARCHAR(20) NOT NULL,
  `requires_professional` TINYINT(1) NOT NULL,
  PRIMARY KEY (`draft_key`, `step_order`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO `tmp_ai_kb_draft`
(`draft_key`,`title`,`keyword`,`question`,`answer`,`category_id`,`equipment_type`,`fault_type`,`symptom`,`synonyms`,`possible_causes`,`safety_level`,`self_check_allowed`,`report_condition`)
VALUES
('power-outage','宿舍整体停电','宿舍停电 全寝断电 所有电器没电','宿舍突然停电，房间里的灯和电器都没电，怎么办？','先确认是本宿舍、楼层还是整栋楼都受影响。不要操作配电箱或反复尝试送电；记录影响范围并联系宿管报修。',1,'宿舍供电','整体断电','房间内多个灯具和电器同时失去供电。',JSON_ARRAY('寝室突然停电','宿舍所有电器没电','房间全断电'),JSON_ARRAY('楼栋或区域供电中断','宿舍供电回路或设备故障'),'MEDIUM',1,'如出现焦味、烟、火花、插座发热或有人触电，立即远离并联系宿管及校方应急人员；确认其他区域供电正常但本宿舍仍整体断电时提交报修。'),
('breaker-trips','宿舍反复跳闸','宿舍跳闸 空开反复跳闸 断电后又跳','宿舍跳闸或恢复供电后又再次跳闸怎么办？','反复跳闸可能涉及设备或线路故障。不要反复合闸、拆配电箱或自行排查线路，停止使用并联系宿管报修。',1,'宿舍供电','反复跳闸','供电中断后保护装置反复动作或无法维持供电。',JSON_ARRAY('宿舍跳闸了','电闸一直跳','合上又跳'),JSON_ARRAY('用电设备或线路异常','供电保护装置检测到异常'),'HIGH',0,'发生反复跳闸、焦味、烟、火花、插座过热或触电风险时立即停止使用并联系宿管；不得继续尝试送电。'),
('outlet-hot-smell','插座发热或有焦味','插座发热 焦味 烟 插头烫','插座或插头发热、有焦味或冒烟怎么办？','这可能是电气安全风险。不要触碰插座或继续使用，也不要自行拆修；远离现场并立即联系宿管或校方应急人员。',1,'插座','过热或焦味','插座、插头或周围出现异常发热、焦味、烟或火花。',JSON_ARRAY('插座烫手','插头有烧焦味','插座冒烟'),JSON_ARRAY('插座或连接处异常','电器或供电回路异常'),'HIGH',0,'出现焦味、烟、火花、明显发热或触电风险时立即远离并联系宿管及校方应急人员；未经专业人员确认不得恢复使用。'),
('hot-water-fluctuation','洗澡水温忽冷忽热','洗澡水忽冷忽热 水温波动 热水不稳定','洗澡时水温忽冷忽热，应该先确认什么？','先记录水温变化是否与其他人同时用水、出水量变化有关。水温过烫或变化剧烈时停止淋浴，避免烫伤并联系宿管报修；不要拆动热水设备或阀门。',1,'热水系统','水温波动','淋浴过程中水温在冷热之间变化，可能伴随或不伴随出水量变化。',JSON_ARRAY('洗澡水一会烫一会凉','热水忽冷忽热','水温忽上忽下'),JSON_ARRAY('同时用水导致供水条件变化','热水系统或混水部件需要检查'),'MEDIUM',1,'水温可能造成烫伤、波动持续或影响多人时停止使用并报修；出现漏水、焦味、烟或触电风险时立即远离并联系宿管。'),
('hot-water-none','宿舍没有热水','没有热水 热水器不出热水 洗澡没热水','宿舍突然没有热水，怎么判断影响范围？','可观察同一时段其他水龙头或相邻房间是否也没有热水，并记录设备显示的提示；不要拆机、触碰电气部件或自行调整阀门。',1,'热水系统','无热水','打开热水后没有热水或热水供应明显不足。',JSON_ARRAY('洗澡没热水','热水器不出热水','热水突然停了'),JSON_ARRAY('区域热水供应中断','宿舍热水设备或管路需要检查'),'MEDIUM',1,'多个房间同时无热水、设备持续异常或问题反复出现时联系宿管报修；如发现漏水、焦味、烟或触电风险立即停止使用并远离。'),
('heater-leak','热水设备周围漏水','热水器漏水 热水设备滴水 水电附近漏水','热水设备周围出现漏水怎么办？','不要触碰湿润的设备、电线或插座，不要继续使用热水设备；远离积水并立即联系宿管报修，由专业人员检查。',1,'热水系统','设备周围漏水','热水设备、管线或附近地面出现水迹、滴水或积水。',JSON_ARRAY('热水器下面漏水','热水设备滴水','热水器周围有积水'),JSON_ARRAY('设备或供水连接处异常','热水系统部件需要检查'),'HIGH',0,'设备漏水、积水接近电气部件或漏水持续时立即停止使用、远离现场并联系宿管；不得触碰设备或尝试拆修。'),
('faucet-drip','水龙头持续滴水','水龙头滴水 关了还漏 水龙头漏水','水龙头关闭后仍持续滴水怎么办？','记录滴水位置和频率，不要拆卸或用工具拧紧部件；如漏水加重、地面湿滑或靠近电器，联系宿管并避免靠近积水。',1,'水龙头','持续滴水','水龙头关闭后出水口或周边仍有滴水。',JSON_ARRAY('水龙头关不住','水龙头一直滴','洗手池龙头漏水'),JSON_ARRAY('水龙头密封部件磨损','供水部件需要检查'),'LOW',1,'漏水加重、无法控制、造成积水或接近电器时停止使用该区域并联系宿管报修。'),
('ceiling-leak','天花板或墙面渗水','天花板漏水 墙面渗水 屋顶滴水','宿舍天花板或墙面出现渗水怎么办？','避开滴水和湿滑区域，不要触碰附近电器、开关或灯具；在安全距离记录位置并立即联系宿管报修。',1,'建筑给排水','天花板或墙面渗水','墙面、天花板或灯具周围出现水迹、滴水或扩大中的湿斑。',JSON_ARRAY('天花板滴水','墙壁渗水','屋顶漏水'),JSON_ARRAY('上方管线或防水层异常','相邻区域漏水'),'HIGH',0,'渗水持续、接近灯具插座、出现鼓包或有坠落风险时立即远离并联系宿管；不得触碰湿润电气设施。'),
('ac-no-cooling','空调运行但不制冷','空调不制冷 空调不凉 吹风不冷','空调开着但房间不凉，哪些基础信息可以先确认？','可确认遥控器当前模式和设定温度、出风口是否被遮挡，以及门窗是否长时间敞开。不要拆机、攀爬或接触室外机；设置无误仍不制冷时联系宿管报修。',4,'空调','制冷效果差','空调有运行迹象但室内温度没有明显改善。',JSON_ARRAY('空调开了不凉','空调吹出来不冷','宿舍空调制冷差'),JSON_ARRAY('运行模式或设定不合适','滤网或设备状态需要检查','制冷系统需要专业检查'),'LOW',1,'设置确认后仍持续不制冷、出现异响、焦味、烟或漏水时停止使用并联系宿管；不得拆机或接触室外机。'),
('ac-water-leak','空调室内机漏水','空调滴水 空调漏水 室内机滴水','空调室内机或附近出现漏水怎么办？','如可安全使用遥控器，可先关闭空调；避开积水，不要触碰湿润的电源、插座或设备，也不要拆开外壳，联系宿管报修。',4,'空调','室内机漏水','空调室内机、墙面或地面出现滴水、湿痕或积水。',JSON_ARRAY('空调滴水到地上','空调室内机漏水','空调下面有水'),JSON_ARRAY('排水或设备部件需要检查','安装或运行状态异常'),'HIGH',0,'漏水持续、接近电气部件或地面积水时立即停止使用并远离；联系宿管安排专业检查。'),
('wifi-connected-no-internet','Wi-Fi已连接但无法上网','WiFi连接没网 校园网已连接无法上网','设备显示已连接 Wi-Fi，但网页无法打开怎么办？','先确认是单台设备还是多台设备都无法上网，再查看是否需要校园网认证。可在自己的设备上断开并重新连接校园 Wi-Fi；不要重置或改动公共路由器配置。',2,'校园网络','已连接但无法访问互联网','终端连接无线网络成功，但网页或应用无法访问网络。',JSON_ARRAY('Wi-Fi有信号没网','校园网连接上不能上网','连上无线但打不开网页'),JSON_ARRAY('校园网认证状态异常','区域网络服务暂时中断','终端网络设置需要检查'),'LOW',1,'多台设备同时无法上网、认证页面持续失败或故障持续时联系学校网络支持；不要分享账号密码或重置公共设备。'),
('campus-auth-failure','校园网认证失败','校园网认证失败 登录不上校园网 WiFi认证','校园网认证页面提示失败或无法登录怎么办？','确认连接的是学校提供的无线网络，并查看页面是否有明确提示；不要把账号密码发送给他人。如多次失败，联系学校网络支持确认账号或认证服务状态。',2,'校园网络','认证失败','连接校园网络后认证页面无法完成登录或反复要求认证。',JSON_ARRAY('校园网登录失败','认证页面进不去','Wi-Fi一直弹认证'),JSON_ARRAY('认证服务暂时异常','账号状态或登录信息需要核对'),'LOW',1,'账号异常提示、认证服务持续不可用或多人同时失败时联系学校网络支持；不要提供密码或尝试绕过认证。'),
('wifi-slow-drop','Wi-Fi网速慢或频繁断开','WiFi很慢 无线网掉线 网络不稳定','校园 Wi-Fi 网速慢或频繁断开，如何整理报修信息？','观察是否只有一台设备受影响、不同位置是否有差异，以及问题发生的大致时间；不要修改公共路由器、DNS 或认证配置。持续影响学习时联系学校网络支持。',2,'校园网络','网络缓慢或断连','网络响应慢、连接频繁中断或特定时段无法稳定使用。',JSON_ARRAY('校园网卡顿','Wi-Fi总掉线','无线网络不稳定'),JSON_ARRAY('区域网络负载或服务异常','无线覆盖或终端连接状态需要检查'),'LOW',1,'多台设备或较大区域持续受影响时联系学校网络支持，并提供发生时间、位置和影响设备数量。'),
('light-flicker','宿舍照明闪烁或不亮','宿舍灯闪烁 灯不亮 照明故障','宿舍灯闪烁或突然不亮，学生可以先确认什么？','只观察是单盏灯还是多个区域同时受影响；不要拆灯罩、更换高处灯具或触碰线路。若有焦味、烟、异常声响或发热，远离并立即联系宿管。',4,'宿舍照明','闪烁或不亮','照明灯持续闪烁、无法点亮或同区域多盏灯同时异常。',JSON_ARRAY('宿舍灯一直闪','房间灯突然不亮','顶灯坏了'),JSON_ARRAY('灯具或控制部件异常','区域供电或线路需要检查'),'MEDIUM',1,'出现焦味、烟、火花、异常发热或多个灯具异常时停止使用相关区域并联系宿管；不得拆卸灯具或接触线路。'),
('door-lock-failure','宿舍门锁无法正常开启','门锁打不开 钥匙拧不动 门禁锁故障','宿舍门锁或门禁无法正常开启怎么办？','确认使用的是对应的钥匙或门禁卡，只进行一次正常、轻柔的尝试；不要强扭、撬锁或拆锁。仍无法开启时联系宿管或值班人员。',3,'宿舍门锁','无法开启','钥匙、门禁卡或门锁无法按正常方式打开宿舍门。',JSON_ARRAY('宿舍门打不开','刷卡门锁没反应','钥匙插入拧不动'),JSON_ARRAY('钥匙或门禁卡状态异常','门锁或读卡部件需要检查'),'MEDIUM',1,'门无法安全开启、人员被困或门锁影响疏散时立即联系宿管和值班人员；不得撬锁或拆卸门锁。'),
('toilet-blockage','马桶排水不畅或堵塞','马桶堵塞 下水慢 冲水后水位升高','马桶排水不畅或水位升高怎么办？','暂停继续冲水，避免溢出；不要倒入强腐蚀性疏通剂或使用工具捅入管道。记录水位和是否溢出，并联系宿管报修。',1,'卫生间排水','排水不畅或堵塞','冲水后水位上升、排水缓慢或水无法正常排走。',JSON_ARRAY('马桶堵了','厕所水下不去','冲水后水位很高'),JSON_ARRAY('排水通道堵塞','公共管道排水异常'),'MEDIUM',1,'水位持续上升、发生溢出、污水外溢或异味明显时停止使用并联系宿管；不要使用化学疏通剂或拆卸管道。'),
('laundry-machine-failure','洗衣机中途停机或无法排水','洗衣机停机 洗衣机不排水 洗衣机报错','公共洗衣机中途停机、报错或无法排水怎么办？','记录设备编号、显示的错误提示和发生阶段；如设备有正常取消或暂停按钮，可按设备界面说明操作。不要强行开门、拆过滤器或触碰设备内部。',4,'公共洗衣机','停机或排水异常','公共洗衣机中途停止、显示错误提示或程序结束后仍有积水。',JSON_ARRAY('洗衣机洗一半停了','洗衣机排不出水','公共洗衣机报错'),JSON_ARRAY('程序或供水排水状态异常','设备需要维护检查'),'MEDIUM',1,'设备漏水、冒烟、异常发热、门锁无法正常解锁或故障重复出现时停止使用并联系设备管理人员；不得拆机或强行开门。'),
('window-glass-damage','窗户玻璃破损或松动','窗户玻璃裂了 玻璃松动 窗户破损','宿舍窗户玻璃破损、开裂或松动怎么办？','远离玻璃和可能坠落区域，提醒室友不要靠近；不要触碰、粘贴或尝试固定玻璃，立即联系宿管报修。',3,'门窗','玻璃破损或松动','窗户玻璃出现裂纹、破损、松动或有碎片掉落风险。',JSON_ARRAY('窗户玻璃裂了','玻璃快掉下来了','窗户破了'),JSON_ARRAY('玻璃或窗框结构受损','外力或老化导致固定异常'),'HIGH',0,'玻璃破损、松动或有坠落风险时立即隔离现场并联系宿管；不得自行触碰或固定。');

INSERT INTO `tmp_ai_step_draft`
(`draft_key`,`step_order`,`instruction`,`success_criteria`,`risk_level`,`requires_professional`)
VALUES
('power-outage',1,'在安全位置观察走廊或相邻房间是否也停电，不要接近或操作配电箱。','确认影响范围是本宿舍、楼层还是更大区域。','LOW',0),
('power-outage',2,'记录房间内是所有灯具和电器都无电，还是只有个别设备无反应。','报修时能描述整体断电或局部故障。','LOW',0),
('hot-water-fluctuation',1,'回想水温变化时是否有人同时使用其他水龙头或淋浴，并记录观察结果。','能说明水温变化是否与同时用水有关；不确定也如实记录。','LOW',0),
('hot-water-fluctuation',2,'观察水温变化时出水量是否同时变化；若水温过烫或波动剧烈，停止淋浴。','能描述水温和出水量是否同步变化，且没有继续暴露于烫伤风险。','LOW',0),
('hot-water-none',1,'观察相邻房间或其他可安全使用的热水点是否也没有热水。','能初步描述问题仅在本房间还是影响多个房间。','LOW',0),
('hot-water-none',2,'如设备显示屏从安全位置可见，记录显示内容；不要触碰或调整设备。','报修时能提供显示内容，或记录为无显示。','LOW',0),
('faucet-drip',1,'从干燥、安全的位置观察滴水来自出水口还是水龙头周边，并记录是否持续。','能向维修人员描述漏水位置和大致频率。','LOW',0),
('ac-no-cooling',1,'查看遥控器显示的运行模式和设定温度，不拆开遥控器以外的设备。','能确认遥控器显示的模式和设定值。','LOW',0),
('ac-no-cooling',2,'观察出风口是否被衣物或家具遮挡；不要打开空调外壳或接触室外机。','出风口未被明显遮挡，或已记录遮挡情况。','LOW',0),
('wifi-connected-no-internet',1,'确认同一网络下是单台设备还是多台设备无法上网，不要记录或发送账号密码。','能判断问题仅在一台设备还是多台设备。','LOW',0),
('wifi-connected-no-internet',2,'在自己的设备上断开后重新连接学校 Wi-Fi，并按学校认证页面提示操作。','设备恢复访问，或仍无法访问且已记录提示内容。','LOW',0),
('campus-auth-failure',1,'确认连接的是学校指定的无线网络，并记录认证页面的错误提示。','能提供网络名称和错误提示，不泄露密码。','LOW',0),
('wifi-slow-drop',1,'记录问题发生的时间、位置，并观察其他设备是否也受影响。','报修时能说明时间、区域和影响设备数量。','LOW',0),
('light-flicker',1,'观察是单盏灯还是多个灯具同时异常；不要触碰灯具、灯罩或线路。','能说明异常范围；如有焦味、烟或发热，立即远离并报修。','LOW',0),
('door-lock-failure',1,'确认钥匙或门禁卡对应当前宿舍，只进行一次正常、轻柔的尝试，不要强扭。','门锁仍无法开启时停止尝试并联系宿管。','LOW',0),
('toilet-blockage',1,'暂停继续冲水，观察水位是否下降或有溢出趋势；不要加入化学疏通剂。','避免水位进一步升高，并能向宿管描述是否溢出。','LOW',0),
('laundry-machine-failure',1,'记录设备编号、错误提示和程序进行到的阶段，不拆机或强行开门。','报修时能提供设备编号和故障提示。','LOW',0);

START TRANSACTION;

INSERT INTO `knowledge_base`
(`title`,`keyword`,`question`,`answer`,`category_id`,`source`,`source_order_id`,`helpful`,`review_status`,`embedding`,`is_deleted`,
 `equipment_type`,`fault_type`,`symptom`,`synonyms`,`possible_causes`,`safety_level`,`self_check_allowed`,`report_condition`,
 `content_version`,`index_status`,`index_modified_at`)
SELECT d.`title`,d.`keyword`,d.`question`,d.`answer`,d.`category_id`,'MANUAL',NULL,0,'PENDING',NULL,0,
       d.`equipment_type`,d.`fault_type`,d.`symptom`,d.`synonyms`,d.`possible_causes`,d.`safety_level`,
       d.`self_check_allowed`,d.`report_condition`,1,'PENDING',NULL
FROM `tmp_ai_kb_draft` d
WHERE NOT EXISTS (
  SELECT 1 FROM `knowledge_base` existing
  WHERE existing.`title`=d.`title`
    AND existing.`keyword`=d.`keyword`
    AND existing.`source`='MANUAL'
);

INSERT INTO `knowledge_step`
(`knowledge_id`,`step_order`,`instruction`,`success_criteria`,`risk_level`,`requires_professional`)
SELECT kb.`id`,s.`step_order`,s.`instruction`,s.`success_criteria`,s.`risk_level`,s.`requires_professional`
FROM `tmp_ai_step_draft` s
JOIN `tmp_ai_kb_draft` d ON d.`draft_key`=s.`draft_key`
JOIN `knowledge_base` kb
  ON kb.`title`=d.`title` AND kb.`keyword`=d.`keyword` AND kb.`source`='MANUAL'
WHERE NOT EXISTS (
  SELECT 1 FROM `knowledge_step` existing
  WHERE existing.`knowledge_id`=kb.`id` AND existing.`step_order`=s.`step_order`
);

COMMIT;

SELECT kb.`review_status`,COUNT(*) AS `draft_count`
FROM `knowledge_base` kb
JOIN `tmp_ai_kb_draft` d ON d.`title`=kb.`title` AND d.`keyword`=kb.`keyword`
WHERE kb.`source`='MANUAL' AND kb.`is_deleted`=0
GROUP BY kb.`review_status`;
