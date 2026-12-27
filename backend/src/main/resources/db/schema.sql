-- 业务表结构，启动时由 spring.sql.init 执行，全部使用 IF NOT EXISTS 保证可重复执行
-- 字段名统一使用驼峰，与实体属性一一对应（实体上不写 @Column，靠 @Table(camelToUnderline = false) 关闭下划线转换）
-- id 用 AUTO_INCREMENT 兜底手工插入，应用侧仍由雪花算法生成；时间列用数据库默认值兜底，应用侧由监听器填充

CREATE TABLE IF NOT EXISTS variety (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    varietyKey     VARCHAR(32)  NOT NULL COMMENT '业务主键，品种类型:代码',
    varietyType    VARCHAR(8)   NOT NULL COMMENT '品种类型 OF / ETF / IDX',
    varietyCode    VARCHAR(16)  NOT NULL COMMENT '6 位代码',
    varietyName    VARCHAR(128) NOT NULL COMMENT '标的名称',
    category       VARCHAR(16)  NOT NULL DEFAULT 'UNKNOWN' COMMENT '基金类型，六类之一',
    trackIndexCode VARCHAR(16)           DEFAULT NULL COMMENT '跟踪指数代码',
    dividendMethod VARCHAR(16)  NOT NULL DEFAULT 'CASH' COMMENT '分红方式 CASH 现金分红 / REINVEST 红利再投',
    dividendOverrides VARCHAR(1024) DEFAULT NULL COMMENT '逐次除息的分红方式覆盖，JSON：日期到 CASH/REINVEST',
    confirmed      TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '类型是否已人工确认',
    createTime     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukVarietyKey (varietyKey),
    KEY idxVarietyCode (varietyCode)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='品种注册表，以品种类型:代码唯一标识一个标的';

CREATE TABLE IF NOT EXISTS holding (
    id          BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    varietyKey  VARCHAR(32)    NOT NULL COMMENT '所持品种的业务主键',
    shares      DECIMAL(20, 4) NOT NULL COMMENT '持有份额',
    costPrice   DECIMAL(20, 4) NOT NULL COMMENT '成本价',
    openDate    DATE           NOT NULL COMMENT '建仓日期',
    status      VARCHAR(16)    NOT NULL COMMENT '持仓状态 HOLDING / CLOSED',
    deleted     INT            NOT NULL DEFAULT 0 COMMENT '逻辑删除标记，0 正常 1 已删除',
    createTime  DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime  DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idxHoldingVarietyKey (varietyKey),
    KEY idxHoldingStatus (status)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='持仓记录，一条记录对应一个品种的一次建仓';

CREATE TABLE IF NOT EXISTS holding_change (
    id          BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    varietyKey  VARCHAR(32)    NOT NULL COMMENT '所持品种的业务主键',
    changeType  VARCHAR(16)    NOT NULL COMMENT '变动类型 BUY 买入 / SELL 卖出',
    shares      DECIMAL(20, 4) NOT NULL COMMENT '本次变动份额，以正数记录',
    unitPrice   DECIMAL(20, 4)          DEFAULT NULL COMMENT '成交单价，买入取成本价，卖出取被扣份额的加权成本',
    afterShares DECIMAL(20, 4)          DEFAULT NULL COMMENT '变动后该品种合计份额',
    note        VARCHAR(255)            DEFAULT NULL COMMENT '备注，买入带身份回显，卖出带扣减说明',
    openDate    DATE                    DEFAULT NULL COMMENT '业务日期，买入为建仓日期，卖出为操作当日',
    holdingId   BIGINT                  DEFAULT NULL COMMENT '买入对应的持仓批次主键，供更正与撤销定位；卖出与历史行为空',
    beforeShares DECIMAL(20, 4)         DEFAULT NULL COMMENT '卖出发生前的合计份额，供更正卖出时核对；买入行为空',
    tradeNo     VARCHAR(64)             DEFAULT NULL COMMENT '来源渠道的交易号，账单导入时写入，用于跨次导入去重；手工录入为空',
    recordType  VARCHAR(16)             DEFAULT NULL COMMENT '记录用途 TRADE / CORRECTION / REVOCATION；旧记录为空由后端兼容分类',
    sourceType  VARCHAR(24)             DEFAULT NULL COMMENT '来源渠道 MANUAL / ALIPAY_IMPORT / SYSTEM；旧记录为空',
    relatedChangeId BIGINT              DEFAULT NULL COMMENT '审计说明指向的原始留痕主键',
    replayOrder BIGINT                  DEFAULT NULL COMMENT '回放稳定排序键，等价账单替换沿用原买入实际排序键；为空按默认规则推算',
    createTime  DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime  DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idxChangeVarietyKey (varietyKey),
    KEY idxChangeCreateTime (createTime),
    KEY idxChangeTradeNo (tradeNo)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='持仓变动历史，买入与卖出逐笔留存，不做覆盖与删除';

CREATE TABLE IF NOT EXISTS strategy_param (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    paramGroup  VARCHAR(16)  NOT NULL COMMENT '参数分组 DIVIDEND / GRID / INDICATOR / ALERT',
    paramKey    VARCHAR(64)  NOT NULL COMMENT '参数名，组内唯一',
    paramValue  VARCHAR(512) NOT NULL COMMENT '参数值，统一按字符串存放',
    paramDesc   VARCHAR(255)          DEFAULT NULL COMMENT '参数说明',
    createTime  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukParamGroupKey (paramGroup, paramKey)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='策略参数，按分组加参数名存放，值统一为字符串';

CREATE TABLE IF NOT EXISTS estimate_error (
    id                    BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    varietyKey            VARCHAR(32)    NOT NULL COMMENT '对应品种的业务主键',
    tradeDate             DATE           NOT NULL COMMENT '交易日',
    estimatedChange       DECIMAL(12, 6)          DEFAULT NULL COMMENT '预估涨跌幅，单位百分点；混合型只给方向与区间时为 null',
    actualChange          DECIMAL(12, 6) NOT NULL COMMENT '实际涨跌幅，单位百分点',
    errorValue            DECIMAL(12, 6)          DEFAULT NULL COMMENT '误差，预估减实际，单位百分点；无点估计时为 null',
    overThreshold         TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '是否超过该类型阈值，混合型为方向未命中或落在区间外',
    thresholdValue        DECIMAL(12, 6)          DEFAULT NULL COMMENT '本次判定所用阈值，百分点；混合型为 null',
    directionHit          TINYINT(1)              DEFAULT NULL COMMENT '方向是否命中，混合型统计用',
    inInterval            TINYINT(1)              DEFAULT NULL COMMENT '实际值是否落在所给区间内，混合型统计用',
    centerChange          DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时内部点估计，百分点；B 档专用，只供区间残差统计',
    intervalWidth         DECIMAL(12, 6)          DEFAULT NULL COMMENT '所给区间宽度，百分点，混合型统计用',
    disclosurePeriod      VARCHAR(16)             DEFAULT NULL COMMENT '重仓股披露期，如 2026Q2',
    holdingCutoffDate     DATE                    DEFAULT NULL COMMENT '当时持仓截止日',
    holdingDisclosureDate DATE                    DEFAULT NULL COMMENT '当时持仓披露日',
    outputTier            VARCHAR(4)              DEFAULT NULL COMMENT '当时输出档位 A / B / C',
    estimateSource        VARCHAR(16)             DEFAULT NULL COMMENT '校准采用的预估来源',
    batchId               BIGINT                  DEFAULT NULL COMMENT '校准使用的正式批次主键',
    snapshotId            BIGINT                  DEFAULT NULL COMMENT '校准使用的预估留存主键',
    createTime            DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime            DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukErrorVarietyDate (varietyKey, tradeDate),
    KEY idxErrorTradeDate (tradeDate)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='误差历史，每个交易日预估与实际净值的对照结果';

CREATE TABLE IF NOT EXISTS estimate_snapshot (
    id                    BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    varietyKey            VARCHAR(32)    NOT NULL COMMENT '对应品种的业务主键',
    tradeDate             DATE           NOT NULL COMMENT '预估所属交易日',
    category              VARCHAR(16)             DEFAULT NULL COMMENT '当时基金类型',
    branch                VARCHAR(24)             DEFAULT NULL COMMENT '当时走的预估分支',
    outputTier            VARCHAR(4)              DEFAULT NULL COMMENT '当时输出档位 A / B / C',
    estimatedChange       DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时输出的点估计，百分点；B、C 档为 null',
    direction             VARCHAR(8)              DEFAULT NULL COMMENT '当时输出的方向 UP / DOWN / FLAT',
    centerChange          DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时内部点估计，百分点；B 档专用，只供区间残差统计',
    intervalLow           DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时区间下限，百分点',
    intervalHigh          DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时区间上限，百分点',
    coverage              DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时持仓覆盖率，百分点',
    evaluable             TINYINT(1)     NOT NULL DEFAULT 1 COMMENT '当时是否给出了可对照输出',
    unavailableReason     VARCHAR(255)            DEFAULT NULL COMMENT '当时不可预估的原因',
    holdingPeriod         VARCHAR(16)             DEFAULT NULL COMMENT '当时持仓报告期',
    holdingCutoffDate     DATE                    DEFAULT NULL COMMENT '当时持仓截止日',
    holdingDisclosureDate DATE                    DEFAULT NULL COMMENT '当时持仓披露日',
    beta                  DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时黄金 β',
    rho                   DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时黄金 AR(1) 系数',
    residualP90           DECIMAL(12, 6)          DEFAULT NULL COMMENT '当时黄金残差 P90，百分点',
    quoteDate             DATE                    DEFAULT NULL COMMENT '当时行情数据日期',
    quoteDateSource       VARCHAR(48)             DEFAULT NULL COMMENT '行情日期来源；旧版未知为空',
    dataCutoffDate        DATE                    DEFAULT NULL COMMENT '当时数据截止日期',
    batchId               BIGINT                  DEFAULT NULL COMMENT '所属正式预估批次，旧版留存为空',
    createTime            DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime            DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukSnapshotVarietyDate (varietyKey, tradeDate),
    KEY idxSnapshotTradeDate (tradeDate)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='当日预估留存，供晚间校准与误差追溯，不可从上游重建';

CREATE TABLE IF NOT EXISTS estimate_formal_batch (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    tradeDate      DATE         NOT NULL COMMENT '正式预估所属交易日',
    computedAt     DATETIME     NOT NULL COMMENT '本次正式预估实际计算时间',
    dataDate       DATE                  DEFAULT NULL COMMENT '本次预估采用的行情日期',
    afterClose     TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否收盘后补算',
    resultJson     LONGTEXT     NOT NULL COMMENT '正式批次完整预估结果，供发信与重试复用同一批数字',
    sendStatus     VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT '发送状态 PENDING / SENT / RESENT / FAILED',
    attemptCount   INT          NOT NULL DEFAULT 0 COMMENT '发送尝试次数',
    sentAt         DATETIME              DEFAULT NULL COMMENT '最近一次发送成功时间',
    contentPath    VARCHAR(512)          DEFAULT NULL COMMENT '最近一次成功发送的正文留存路径',
    createTime     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukFormalBatchTradeDate (tradeDate)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='收盘前正式预估批次，固定邮件与晚间校准共用的同一批结果';

CREATE TABLE IF NOT EXISTS estimate_gold_beta (
    id          BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    varietyKey  VARCHAR(32)    NOT NULL COMMENT '对应品种的业务主键',
    tradeDate   DATE           NOT NULL COMMENT '记录日，与校准日一致',
    beta        DECIMAL(12, 6) NOT NULL COMMENT '对黄金 ETF 的滚动 β',
    alpha       DECIMAL(12, 6)          DEFAULT NULL COMMENT '回归截距，百分点',
    rho         DECIMAL(12, 6)          DEFAULT NULL COMMENT 'AR(1) 误差系数 ρ',
    residualP90 DECIMAL(12, 6)          DEFAULT NULL COMMENT '回归残差绝对值的 P90，百分点',
    samples     INT                     DEFAULT NULL COMMENT '参与估计的配对样本数',
    fallback    TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '是否因样本不足退化为代理直取',
    createTime  DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime  DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukGoldBetaVarietyDate (varietyKey, tradeDate),
    KEY idxGoldBetaTradeDate (tradeDate)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='黄金 β 记录，供 β+AR(1) 估计复用与交叉校验';

CREATE TABLE IF NOT EXISTS send_record (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    sendDate    DATE         NOT NULL COMMENT '发送日期',
    sendPoint   VARCHAR(16)  NOT NULL COMMENT '发送时点 MORNING / NOON / PRE_CLOSE / EVENING',
    status      VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT '发送状态 PENDING / SENT / FAILED / RESENT',
    sentTime    DATETIME              DEFAULT NULL COMMENT '实际发送时间',
    failReason  VARCHAR(512)          DEFAULT NULL COMMENT '失败原因',
    contentPath VARCHAR(255)          DEFAULT NULL COMMENT '邮件正文路径，曾投递成功时保留最近成功正文',
    lastAttemptContentPath VARCHAR(255) DEFAULT NULL COMMENT '最近一次投递尝试的正文路径',
    everSucceeded TINYINT(1) NOT NULL DEFAULT 0 COMMENT '该时点是否曾至少成功投递一次',
    attemptCount INT         NOT NULL DEFAULT 0 COMMENT '投递尝试次数',
    createTime  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukSendDatePoint (sendDate, sendPoint)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='发送留痕，每个交易日每个时点一条记录';

CREATE TABLE IF NOT EXISTS fund_catalog (
    id         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    fundCode   VARCHAR(16)  NOT NULL COMMENT '6 位基金代码',
    fundName   VARCHAR(255) NOT NULL COMMENT '基金简称',
    fundType   VARCHAR(32)           DEFAULT NULL COMMENT '天天基金原始类型，如 混合型-灵活',
    createTime DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukFundCode (fundCode),
    KEY idxFundName (fundName)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='基金全集缓存，供代码消歧查表，可随时重建';

CREATE TABLE IF NOT EXISTS fund_net_worth (
    id                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    fundCode           VARCHAR(16)    NOT NULL COMMENT '6 位基金代码',
    netWorthDate       DATE           NOT NULL COMMENT '净值日期',
    unitNetWorth       DECIMAL(16, 6) NOT NULL COMMENT '单位净值',
    equityReturn       DECIMAL(12, 6)          DEFAULT NULL COMMENT '当日净值回报，单位百分点',
    accumulatedNetWorth DECIMAL(16, 6)         DEFAULT NULL COMMENT '累计净值，含历史现金分红，上游不提供时为 null',
    createTime         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukNetWorthFundDate (fundCode, netWorthDate),
    KEY idxNetWorthDate (netWorthDate)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='基金历史净值序列，供指标计算与晚间校准复用，可从上游重建';

CREATE TABLE IF NOT EXISTS source_event (
    id          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    source      VARCHAR(32)  NOT NULL COMMENT '数据源名，如 eastmoney / tencent / sina / csindex',
    target      VARCHAR(64)           DEFAULT NULL COMMENT '取数目标，如基金代码或标的后缀',
    success     TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否成功',
    failureKind VARCHAR(16)           DEFAULT NULL COMMENT '失败类型 STRUCTURE / NETWORK / NO_DATA / THROTTLED',
    message     VARCHAR(512)          DEFAULT NULL COMMENT '失败或异常说明，截断到列宽以内',
    happenedAt  DATETIME     NOT NULL COMMENT '发生时间',
    createTime  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idxSourceHappened (source, happenedAt),
    KEY idxSourceHappenedAt (happenedAt)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='数据源取数留痕，成功与失败都记一条，供判断上游改版频率';

CREATE TABLE IF NOT EXISTS index_dividend (
    id             BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键，应用侧雪花生成，未提供时由数据库自增',
    indexCode      VARCHAR(16)    NOT NULL COMMENT '指数代码，如 000922',
    indexName      VARCHAR(128)            DEFAULT NULL COMMENT '指数中文全称',
    dataDate       DATE           NOT NULL COMMENT '股息率数据日期，页面与邮件必须显示，过期不参与加减仓建议',
    dividendYield  DECIMAL(12, 6)          DEFAULT NULL COMMENT '策略使用的股息率，单位百分点，优先计算用股本口径',
    dividendYield1 DECIMAL(12, 6)          DEFAULT NULL COMMENT '股息率1（总股本），单位百分点',
    dividendYield2 DECIMAL(12, 6)          DEFAULT NULL COMMENT '股息率2（计算用股本），单位百分点',
    source         VARCHAR(16)    NOT NULL COMMENT '数据来源 AUTO 自动抓取 / MANUAL 手工覆盖',
    createTime     DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updateTime     DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY ukDividendIndexDate (indexCode, dataDate),
    KEY idxDividendDataDate (dataDate)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='指数股息率，按指数与数据日期唯一，手工覆盖同一日期时替换自动抓取';
