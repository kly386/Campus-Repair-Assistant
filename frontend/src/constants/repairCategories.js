export const REPAIR_CATEGORIES = [
  {
    id: 1,
    name: '水类故障',
    code: 'WATER',
    note: '原“水电维修”中的水类问题；历史水电工单默认归此类',
    items: [
      '水龙头/阀门维修',
      '停水/水压不足/水量小',
      '马桶/蹲便器冲水阀/水箱故障',
      '下水道/排水管堵塞',
      '排水软管/管件维修',
      '水管漏水/爆管',
      '水表故障/阀门/读数异常',
      '屋顶/墙面漏水（备注位置）'
    ]
  },
  {
    id: 2,
    name: '网络通讯',
    code: 'NETWORK',
    items: [
      '校园网认证失败/无法跳转/频繁掉线',
      '无线WiFi无信号/信号差/连不上',
      '有线网络/网口/网线接入',
      '路由器/交换机/分流器故障',
      '电脑网络异常（拨号/远程服务/账号连接问题）',
      '打印机联网',
      '座机电话',
      '其他网络问题'
    ]
  },
  {
    id: 3,
    name: '门窗家具',
    code: 'FURNITURE',
    items: [
      '门锁/钥匙',
      '寝室门/厕所门/阳台门',
      '窗户/玻璃',
      '床/床架',
      '桌椅/抽屉',
      '衣柜/柜体',
      '其他门窗家具'
    ]
  },
  {
    id: 4,
    name: '设备与电器',
    code: 'APPLIANCE',
    note: '原“宿舍电器”',
    items: ['宿舍空调', '热水器/淋浴设备', '直饮水机', '洗衣机/烘干机等公共电器', '其他设备故障']
  },
  {
    id: 5,
    name: '其他报修',
    code: 'OTHER',
    note: '兜底分类（含原“报修咨询”）',
    items: ['无法归类的报修', '咨询/其他（兜底）']
  },
  {
    id: 6,
    name: '电类故障',
    code: 'ELECTRIC',
    note: '原“水电维修”中的电类问题；新单优先选此类',
    items: [
      '室内灯具/灯泡/日光灯/节能灯',
      '开关/插座维修',
      '电表故障/计量异常',
      '停电/跳闸/线路故障',
      '电风扇/排气扇及开关',
      '楼道灯/路灯/公共照明',
      '其他电类故障'
    ]
  },
  {
    id: 7,
    name: '土建设施',
    code: 'CIVIL',
    items: [
      '地砖/地面破损',
      '墙体/墙皮/瓷砖脱落',
      '洗手盆/台盆损坏',
      '蹲便器/坐便器损坏（非堵塞）',
      '天花/吊顶/公共设施损坏',
      '其他土建问题'
    ]
  }
];

export const REPAIR_CATEGORY_MAP = Object.fromEntries(REPAIR_CATEGORIES.map((c) => [c.id, c.name]));

export function getRepairCategoryName(id) {
  if (id === null || id === undefined || id === '') return '未选择';
  return REPAIR_CATEGORY_MAP[Number(id)] || ('分类#' + id);
}

export function findRepairCategoryById(id) {
  return REPAIR_CATEGORIES.find((c) => c.id === Number(id)) || null;
}
