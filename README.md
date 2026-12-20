# Campus-Repair-Assistant

校园快修服务助手

## 项目简介

校园快修的统一入口 + 智能调度中枢——学生一句话 + 一张照片完成报修，系统自动理解故障、分流自助解决或派单、全程跟踪，并把每次维修沉淀为知识资产。

## 核心功能

- **智能报修**：文字 + 拍照描述故障，多模态理解后自动补全楼栋、预约时间、紧急度等字段，生成结构化工单
- **自助诊断**：基于维修知识库（维修手册 + 历史工单）的 RAG 问答，如"路由器亮红灯怎么办"，能自修就分流
- **调度 Agent**：按故障类别、位置、师傅排班与时间窗自动匹配派单，冲突检测，支持改约
- **进度跟踪**：状态机全流程通知（提交/接单/上门/待验收/完成），支持取消、改约
- **评价与知识沉淀**：完成后的评分与维修结论，清洗后回流知识库，持续提升诊断准确率
- **运营看板**：维修量、平均响应/完成时长、满意度、高频故障 Top 榜

## 技术栈

- **前端**：Vue 3 + Vite + Element Plus + ECharts
- **后端**：Spring Boot + JPA + MySQL
- **AI**：大语言模型 API 接入（多模态理解 + RAG 问答）

## 开发环境与软件版本

| 软件 | 版本 |
|------|------|
| Java | 17+（pom 指定 17，Lombok 1.18.42 兼容更高 JDK） |
| Maven | 3.9.x（或用后端自带 mvnw / IDEA Maven） |
| Spring Boot | 3.3.4 |
| Node.js | 18+ |
| npm | 9+ |
| Vue | 3.5.10 |
| Vite | 5.4.8 |
| Element Plus | 2.8.4 |
| ECharts | 5.5.1 |
| MySQL | 8.x |
| Tomcat | 11.0.x（集群部署） |
| Nginx | 1.24.x（集群部署） |

## 项目结构

```
Campus-Repair-Assistant/
├── frontend/          # Vue3 前端（学生端 + 师傅端 + 管理看板）
├── backend/           # Spring Boot 后端（分层：controller/service/repository/entity/dto/config）
├── deploy/            # Tomcat / Nginx / MySQL 集群配置模板
├── docs/              # 课程设计文档
│   ├── sql/           # 数据库脚本（init.sql）
│   ├── api/           # API 接口文档
│   ├── 索引.md        # 文档目录与提交清单
│   ├── 需求分析.md    # 系统功能分析说明书
│   ├── 数据项设计.md  # 核心数据项定义（15 张业务表）
│   ├── 技术难点分析.md# 技术难点与方案
│   ├── 接口设计.md    # 系统接口设计文档
│   ├── 详细设计.md    # 系统详细设计
│   ├── 部署文档.md    # 系统安装部署文档（含Docker）
│   ├── Tomcat集群部署文档.md # Nginx + 双 Tomcat 11 + MySQL 集群部署
│   ├── 操作手册.md    # 系统操作说明书
│   └── 开发规范.md    # 小组开发规范
└── README.md
```

## 角色说明

| 角色 | 功能 |
|------|------|
| 学生 | 报修 / 跟踪进度 / 评价 |
| 维修师傅 | 接单 / 处理 / 提交结果 |
| 管理员 | 排班 / 运营看板 / 规则配置 |

## 快速开始

### 前端
```bash
cd frontend
npm install
npm run dev
```

### 后端
```bash
cd backend
mvn spring-boot:run
```

> 数据库密码本地通过 `DB_PASSWORD` 覆盖，默认仅开发用；推荐写入被 `.gitignore` 排除的 `backend/src/main/resources/application-local.properties`。复制 `.env.example` 后，自助诊断聊天模板选择 DeepSeek Flash：填写 `DEEPSEEK_API_KEY`，地址为 `https://api.deepseek.com`、模型为 `deepseek-flash`（详见 [DeepSeek API 文档](https://api-docs.deepseek.com/)）。未设置 `AI_CHAT_PROVIDER` 时，后端仍默认使用智谱。报修解析继续独立使用 `AI_API_KEY`；向量化仍使用 `SILICONFLOW_API_KEY`。后端默认端口 8081。Docker Compose 开发环境包含 MySQL 和持久化 Chroma，默认启用 Chroma 检索；在根目录 `.env` 中设置 `MYSQL_ROOT_PASSWORD` 和 `SILICONFLOW_API_KEY`。未配置 Embedding Key 时仍可启动，但向量同步不可用，检索会回退到现有路径。
>
> 安全配置说明：`application-local.properties` 中的敏感值使用 `ENC(v1:...)` 密文，主密钥通过 `.env` 的 `CONFIG_ENC_KEY`、`PARAM_CRYPTO_KEY`、`DB_CRYPTO_KEY` 注入（可使用 `scripts/run-backend.ps1` 一键加载）；前端在根目录 `.env` 设置同一 `VITE_PARAM_CRYPTO_KEY` 后自动启用接口参数加密信封。启动时会自动迁移历史明文敏感字段与明文密码。完整说明见 [docs/安全加固策略-纯小白代码导读.md](docs/安全加固策略-纯小白代码导读.md)。

### Docker Compose 全栈（MySQL + Chroma + 后端 + 前端）
```bash
docker compose up -d
docker compose ps
docker compose logs -f backend chroma
```

Chroma 数据保存在 `chroma-data` volume；开发环境只将 Chroma 端口绑定到本机 `127.0.0.1:8000`。不要把本地 `.env` 中的密钥提交到仓库。

### Tomcat 集群部署

后端已支持 WAR 打包（`mvn clean package` 产出 `target/ROOT.war`），可部署到外部 Tomcat 11。本机双 Tomcat 集群方案（Nginx + 双端口 8080/8081 + Docker MySQL 主从，零虚拟机）的实例规划、Tomcat 参数、一键安装、滚动更新发布与运维检查见 [docs/Tomcat集群部署文档.md](docs/Tomcat集群部署文档.md)。

## 开发规范

- 每人负责一个功能模块（前后端都由本人完成）
- 在 `feature/功能名` 分支上开发
- 完成后发起 Pull Request 合并到 main

## 团队分工

> 分工原则：每人负责一个功能模块（前后端均由本人完成）；组长承担调度模块并统筹全项目。以下为答辩/实际分工口径。

| 成员 | 负责功能 | 备注 |
|------|----------|------|
| 开璐瑶（组长） | 接单工作台、调度派单/冲突检测/改约/排班、ES全文搜索、日志审计中心、调度定时任务 | 兼项目搭建/部署统筹、整体联调、文档/答辩；主答技术点：全文检索（ES）、日志（含traceId/审计） |
| 闵娟 | 知识库、自助诊断、知识管理 | 主答技术点：WebSocket（实时诊断链路） |
| 杨思彤 | 登录/注册/找回密码、服务评价、消息中心、实时计算流（业务侧） | 主答技术点：安全策略、RBAC（与登录/鉴权链路绑定） |
| 钟心茹 | 我的画像（行为采集/特征实时计算/用户交互图/可解释实时推荐/行为分析看板）、文件上传 | 主答技术点：文件分片与断点续传/秒传；实时推荐/行为分析展示 |
| 伍梦圆 | 智能报修、报修工单、数据持久化、数据大屏 | 主答技术点：数据持久化、数据大屏/实时展示、Redis、消息队列（Kafka+Outbox） |

### 职责边界

- 调度与工作台：接单工作台（Workbench）、调度派单/冲突检测/改约/排班、ES检索、日志审计由开璐瑶负责；排班数据由调度模块统一维护。
- 知识库与诊断：知识库CRUD/知识管理/自助诊断（RAG+WebSocket）由闵娟负责，`knowledge_base` 契约与字段变更先同步 `docs/数据项设计.md`。
- 登录与安全：登录/注册/找回密码、JWT会话、RBAC权限与安全策略由杨思彤负责；评价与消息通知由杨思彤负责。
- 画像与文件：我的画像/行为采集/实时推荐/行为分析看板、文件上传（MinIO分片/秒传）由钟心茹负责。
- 报修与大屏：智能报修/报修工单/数据持久化/数据大屏由伍梦圆负责。
- 公共约定：每人负责本人模块的前后端与联调；接口/字段变更先同步文档，避免影响他人模块。
