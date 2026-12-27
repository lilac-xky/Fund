# 基策罗盘

支付宝取消基金当日预估净值之后，盘中就再也没有地方能看到手里这些基金今天大概涨跌多少。这个工具把这件缺失补上：每天四个时点自动算一遍、邮件发到手机上，买卖仍然在支付宝或券商手动完成。

服务对象只有一个人——持有十来只场外基金和场内 ETF 的使用者本人。所以它没有多用户、没有权限体系、没有管理后台，所有设计只服务一件事：**在收盘前把「今天大概怎么样」和「要不要动手」讲清楚，并且讲错了自己认账。**

## 它到底解决什么

一个人持有十来只基金，盘中会同时遇到三个问题。

**看不到。** 基金净值每天只公布一次，盘中涨跌是黑箱。想知道今天够不够卖，只能一家家翻重仓股和指数，十来只翻下来半小时就没了。

**记不住。** 红利该在股息率多少时加多少仓、网格格子划在哪、债券横盘多久该换——这些规则本来各有依据，但临场只能拍脑袋，或者干脆忘了自己定的规则。

**改不掉。** 追高被套、债基横盘一个月后忍不住换到不熟的红利、连亏几天想割肉。这些错误反复发生，因为发生的时候没有任何东西拦一下。

对应地，工具做三件事：**算当天涨跌**、**按既定规则给建议**、**把过去的错误固化成会触发的警示**。三件事都不承诺"帮你赚钱"，只承诺"不让判断悬空，不让规则失效"。

## 最难的不是页面

项目真正的难点只有一个：**预估值从哪来**。

支付宝不给，就只能自己推——用季报披露的重仓股加权，或者跟踪的指数。这条路的误差到底能不能接受，不能靠感觉，所以开工第一件事是探针：15 只真实基金（股票型 4 / 混合型 4 / 红利 2 / 黄金 2 / 债券型 3）× 每只 60 个交易日逐日走查，再用 261 个交易日复核稳健性。结论**按类型分裂**：

- 股票型、场内 ETF、红利、债券型：误差在可接受范围，可以给具体数字
- 黄金：直取误差偏大，加 β 校正后达标
- **混合型：点估计达不到可用精度，放弃数字**

最后一条是项目里最重要的一个决定。混合型的误差几乎是白噪声，加任何因子都修不动，继续给一个精确数字是自欺。所以混合型改成承诺「方向 + 区间」——不给单一数字，但告诉你方向，以及这个方向所对应的波动可能范围是多大。

这类「认怂但不含糊」的判断还有几处，都记在 `docs/04-research/` 里。**宁可说清楚能算到什么程度，也不给一个看着精确、实际误导下单的数。**

## 一天四个时点

| 时点 | 时间 | 给你什么 |
|------|------|---------|
| 早盘 | 09:30 | 持仓方向与市场冷暖，确认今天进攻还是防守 |
| 午盘 | 11:30 | 上午行情是否延续，指数与 ETF 走势、技术指标状态 |
| 收盘前 | 14:45 | **主产出**：每只预估 + 可信度 + 策略提醒 + 建议金额 |
| 晚间 | 20:00 | 拿当日实际净值对照白天的预估，逐只算误差 |

收盘前那封是重点：离收盘还有 15 分钟，还来得及操作。晚间那封是自我检验：今天哪几只算偏了、偏多少、这只基金还值不值得信它。

四个时点各发一封邮件，页面同步可查。漏跑有启动补跑和每小时巡检兜住，服务器重启不至于让某天凭空消失。

## 预测错了怎么办

这是这类工具最容易含糊过去的地方，所以它被做成了明面上的机制。

每天的预估值都留档，当晚拿真净值逐只对账，误差写进历史。一只基金的历史误差决定它明天还有没有资格给数字：

- 误差够小 → **A 档**，给具体数字
- 方向准、区间靠谱 → **B 档**，只给方向与区间，不给数字
- 都不行 → **C 档**，连方向都不给

档位不是人定的，是这台机器拿这只基金自己的历史成绩算出来的。算不准的基金自动降级，而不是持续输出一个没人验证过自信。

区间也不是拍脑袋给的。它的宽度来自这只基金自己的历史误差，装不住就说明不可信，此时退回只给方向。**区间的价值在于它的位置**——同一个「看涨」，`−2.50 ~ +4.80` 和 `+2.51 ~ +9.81` 显然不是一回事，前者是小涨，后者可能大涨。

## 技术选型

单人项目、每天跑几次、数据量以千行计。选型一律按这个规模来，不为将来可能的规模提前付成本。

| 层 | 选型 |
|----|------|
| 后端 | Java 21 + Spring Boot 3.5.14，统一 `Result` 返回，`@Scheduled` 定时 |
| 数据访问 | MyBatis-Flex 1.11 + HikariCP，表结构简单，不引入 JPA |
| 存储 | MySQL 存业务数据，Redis 存行情缓存与登录态 |
| 前端 | Vue 3.5 + Vite 8 + Pinia + Tailwind 4，前后端分离，后端只出 JSON |
| 解析 | Hutool 5.8、Apache POI（只用于中证官网的老式 `.xls`） |
| 部署 | 宝塔托管 jar + Nginx 反代 + HTTPS，单机单应用，不上容器 |

不引入消息队列、不上微服务、不做容器编排。这个项目全部价值在口径精确，不在架构先进。

## 目录

```
backend/src/main/java/com/lilac/
├── controller/  REST 入口，统一返回 Result<T>
├── adapter/     外部数据源：基金全集、净值与持仓、盘中行情、中证股息率
├── engine/      预估引擎：四条分支、档位判定、可信度、区间与误差统计
├── strategy/    红利、网格、债券、指标、历史教训
├── task/        四个时点调度、补跑、时钟跳变保护
├── mail/        邮件组装与投递
├── report/      CSV 导出与复盘取数
├── service/     业务编排（含回测重放）
├── domain/      实体、DTO、VO
├── mapper/      MyBatis-Flex BaseMapper
├── auth/        登录鉴权与会话
└── init/        启动自检、加列、目录初始化

frontend/src/
├── api/        接口层，由 Apifox 生成，禁止手改
├── services/   页面级数据编排
├── stores/     Pinia 仓库，含断网缓存回放
├── layout/     布局壳（顶栏、行情条、侧栏）
├── views/      12 个页面
└── ui/         基础组件

docs/
├── 01-requirements/   PRD 与访谈记录
├── 02-tech/           技术 PRD、决策记录
├── 03-plan/           路线图与 issue
├── 04-research/       探针结论与实测数据
├── 05-conventions/    编码与协作规范
└── 06-features/       每个功能的实现文档
```

## 跑起来

需要 JDK 21、Maven 3.9+、Node 22.18+ 或 24.12+、MySQL（库名 `fund`）、Redis。

```bash
cd backend
mvn clean package -DskipTests
java -jar target/backend-0.4.0.jar
```

默认 `dev` 配置，端口 9090，上下文路径 `/api`，接口形如 `http://127.0.0.1:9090/api/xxx`。开发时直接运行 `BackendApplication`。

```bash
cd frontend
npm install
npm run dev        # 开发服务器
npm run build      # 类型检查 + 构建
npm run type-check # 仅类型检查
npm run format     # Prettier 格式化
```

生成前端接口代码由使用者本人执行，令牌只放本机环境变量、不要写进仓库：

```bash
cd frontend
export APIFOX_ACCESS_TOKEN=...    # Apifox 头像 → 账号设置 → API 访问令牌
npm run openapi
# 或在 Apifox 导出 OpenAPI JSON 后基于本地文件生成
APIFOX_OPENAPI_FILE=./apifox-openapi.json npm run openapi
```

后端回归需使用独立测试库、隔离 Redis、临时数据目录与模拟邮件出口。两项原邮件测试断言已按 FIX-062 的邮件收敛要求更新：未触发债券提醒不再输出“未达阈值”，无策略/网格内容时不渲染空段；修改后邮件测试 21 项通过。前端当前没有独立测试脚本，只提供格式化与类型检查。

**十三张业务表**由 `backend/src/main/resources/db/schema.sql` 在启动时自动创建（全部 `IF NOT EXISTS`），旧库的加列由 `SchemaColumnUpgrader` 补齐，不需要手工建表。

**这六张表不可从上游重建，要单独备份**：`holding` 与 `holding_change`（持仓与买卖流水）、`strategy_param`（手工设定的策略参数）、`estimate_snapshot`（当日预估留档）、`estimate_error`（误差历史）、`estimate_formal_batch`（正式预估批次及发送追踪）。快照的 `batchId` 关联正式批次；正式批次缺失时，旧版无批次快照仍按历史口径保留。完整升级、恢复与重复执行要求见 `docs/02-tech/REFACTOR-数据库升级与回退.md`。

`fund_catalog`、`fund_net_worth`、`index_dividend`、`estimate_gold_beta`、`source_event` 都能重新生成或不影响业务，`send_record` 只是发送留痕。

数据库与 Redis 连接在 `backend/src/main/resources/application-dev.yml`，该文件已被 `.gitignore` 排除。

邮件的主机、账号、授权码全部只写在 `backend/config/secrets.env`（同样不进 Git，模板见 `secrets.env.example`）。`application.yml` 里不含任何邮箱地址，因此可以提交；任何接口都不会回显这些值。

## 几条硬规矩

这些规矩在仓库里由 `AGENTS.md` 约束，人和 AI 同样适用。列出几条影响协作方式的：

- **接口层不许手写。** `frontend/src/api/` 由 Apifox 从后端 Controller 生成，手改会在下次生成时被覆盖。要新接口就先写 Controller，再由使用者本人执行生成。
- **提交只能由使用者本人做。** 代理不允许执行任何改变仓库状态的 git 操作，改动完成后给出可复制的提交命令。
- **注释只写单行。** 后端每个函数都要有一行注释，每个类都要有一句说明，禁止大段解释性注释块，禁止保留被注释掉的死代码。
- **Controller 统一返回 `Result<T>`。** 校验失败抛 `BusinessException`，由全局异常处理器兜口，不在 Controller 里手工拼错误返回。
- **功能做完必须写文档。** 落在 `docs/06-features/<模块>/`，必含：功能目标、实现位置、接口与数据结构、关键决策与取舍、已知限制与风险、验证方式。写「为什么这么做」和「哪里可能出问题」，不抄代码。

完整规范见 [AGENTS.md](AGENTS.md)。

## 文档在哪

按阶段分层，从一个入口进去就能找到全部：

| 想了解 | 入口 |
|--------|------|
| 这工具要做什么 | [需求 PRD](docs/01-requirements/PRD.md) |
| 技术怎么定、为什么这么定 | [技术 PRD](docs/02-tech/TECH-PRD.md) · [决策记录](docs/02-tech/decisions.md) |
| 做到哪了、还剩什么 | [路线图](docs/03-plan/ROADMAP.md) · [issue 清单](docs/03-plan/ISSUES.md) |
| 重构先改哪里、如何验收 | [重构计划](docs/03-plan/REFACTOR.md)（仅本地留存） |
| 估算精度的实测依据 | [研究目录](docs/04-research/) |
| 编码规范 | [规范目录](docs/05-conventions/) |
| 某个功能具体怎么实现 | [功能文档索引](docs/06-features/README.md) |
| 重构后还需改什么、如何复审 | [重构复审整改交接单](docs/03-plan/REFACTOR-FOLLOWUP.md)（仅本地留存） |
| 第二轮复审发现了哪些问题 | [第二轮复审整改交接单](docs/03-plan/REFACTOR-FOLLOWUP-R2.md)（仅本地留存） |
| 账本与历史结果修复 | [第二轮复审整改实现](docs/06-features/domain/FIX-REFACTOR-R2-账本与历史结果复审整改.md)（仅本地留存） |
| 第三轮账单替换怎么改、怎么验收 | [第三轮账单替换整改方案](docs/03-plan/REFACTOR-FOLLOWUP-R3-账单替换整改方案.md)（仅本地留存） |
| 账单替换与持仓回放的实现 | [第三轮复审整改实现](docs/06-features/domain/FIX-REFACTOR-R3-账单替换与持仓回放.md)（仅本地留存） |
| 本轮重构的实现与验收 | [缓存隔离](docs/06-features/estimate/REFACTOR-P0-01-预估缓存隔离.md) · [正式批次](docs/06-features/estimate/REFACTOR-P0-02-正式预估批次.md) · [流水分类](docs/06-features/holding/REFACTOR-P0-03-结构化持仓流水.md) · [分支统一](docs/06-features/estimate/REFACTOR-P1-01-统一预估分支.md) · [日历时钟](docs/06-features/task/REFACTOR-P1-02-统一交易日历与时钟.md) · [成交计算](docs/06-features/holding/REFACTOR-P1-03-持仓成交计算抽取.md) · [导入拆分](docs/06-features/holding/REFACTOR-P1-04-导入分组与手工清理抽取.md) · [页面拆分](docs/06-features/web/REFACTOR-P1-05-拆分大型页面.md) · [查询装配](docs/06-features/holding/REFACTOR-P1-06-持仓查询装配抽取.md) |

`docs/06-features/` 下有四十多份实现文档，按模块分目录，每份写完就不再回改——它记录的是**当时的决定和当时的取舍**，不是最新状态。要看现状以代码为准。

## 一处已知偏差

`docs/02-tech/TECH-PRD.md` v0.4 定案的是 Java 25 + Spring Boot 4.1.1 + Spring Data JPA，但仓库实际是 **Java 21 + Spring Boot 3.5.14 + MyBatis-Flex 1.11.1**。

按「以现有代码为准」实现，未引入任何 JPA 注解。该偏差待裁定后统一回写 TECH-PRD，在此说明以免读者对着文档找不到对应代码。
