package com.lilac.init;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表结构升级，为已存在的旧表补上新增列，schema.sql 的 IF NOT EXISTS 管不到加列
 */
@Slf4j
@Component
@Order(1)
public class SchemaColumnUpgrader implements ApplicationRunner {

    private static final Map<String, Map<String, String>> REQUIRED_COLUMNS = new LinkedHashMap<>();

    private static final Map<String, List<String>> NULLABLE_COLUMNS = new LinkedHashMap<>();

    static {
        Map<String, String> errorColumns = new LinkedHashMap<>();
        errorColumns.put("thresholdValue", "DECIMAL(12, 6) DEFAULT NULL COMMENT '本次判定所用阈值，百分点；混合型为 null'");
        errorColumns.put("directionHit", "TINYINT(1) DEFAULT NULL COMMENT '方向是否命中，混合型统计用'");
        errorColumns.put("inInterval", "TINYINT(1) DEFAULT NULL COMMENT '实际值是否落在所给区间内，混合型统计用'");
        errorColumns.put("centerChange",
                "DECIMAL(12, 6) DEFAULT NULL COMMENT '当时内部点估计，百分点；B 档专用，只供区间残差统计'");
        errorColumns.put("intervalWidth", "DECIMAL(12, 6) DEFAULT NULL COMMENT '所给区间宽度，百分点，混合型统计用'");
        errorColumns.put("holdingCutoffDate", "DATE DEFAULT NULL COMMENT '当时持仓截止日'");
        errorColumns.put("holdingDisclosureDate", "DATE DEFAULT NULL COMMENT '当时持仓披露日'");
        errorColumns.put("estimateSource", "VARCHAR(16) DEFAULT NULL COMMENT '预估来源 SNAPSHOT / RECOMPUTED'");
        errorColumns.put("batchId", "BIGINT DEFAULT NULL COMMENT '校准使用的正式批次主键'");
        errorColumns.put("snapshotId", "BIGINT DEFAULT NULL COMMENT '校准使用的预估留存主键'");
        REQUIRED_COLUMNS.put("estimate_error", errorColumns);
        // 混合型只给方向与区间时没有点估计，这两列必须允许为空，否则只能写假数字
        NULLABLE_COLUMNS.put("estimate_error", List.of("estimatedChange", "errorValue"));

        Map<String, String> snapshotColumns = new LinkedHashMap<>();
        snapshotColumns.put("centerChange",
                "DECIMAL(12, 6) DEFAULT NULL COMMENT '当时内部点估计，百分点；B 档专用，只供区间残差统计'");
        snapshotColumns.put("batchId",
                "BIGINT DEFAULT NULL COMMENT '所属正式预估批次，旧版留存为空'");
        snapshotColumns.put("quoteDateSource",
                "VARCHAR(48) DEFAULT NULL COMMENT '行情日期来源；旧版未知为空'");
        REQUIRED_COLUMNS.put("estimate_snapshot", snapshotColumns);

        Map<String, String> netWorthColumns = new LinkedHashMap<>();
        netWorthColumns.put("accumulatedNetWorth",
                "DECIMAL(16, 6) DEFAULT NULL COMMENT '累计净值，含历史现金分红，上游不提供时为 null'");
        REQUIRED_COLUMNS.put("fund_net_worth", netWorthColumns);

        Map<String, String> changeColumns = new LinkedHashMap<>();
        changeColumns.put("holdingId",
                "BIGINT DEFAULT NULL COMMENT '买入对应的持仓批次主键，供更正与撤销定位；卖出与历史行为空'");
        changeColumns.put("beforeShares",
                "DECIMAL(20, 4) DEFAULT NULL COMMENT '卖出发生前的合计份额，供更正卖出时核对；买入行为空'");
        changeColumns.put("tradeNo",
                "VARCHAR(64) DEFAULT NULL COMMENT '来源渠道的交易号，账单导入时写入，用于跨次导入去重；手工录入为空'");
        changeColumns.put("recordType",
                "VARCHAR(16) DEFAULT NULL COMMENT '记录用途 TRADE / CORRECTION / REVOCATION；旧记录为空由后端兼容分类'");
        changeColumns.put("sourceType",
                "VARCHAR(24) DEFAULT NULL COMMENT '来源渠道 MANUAL / ALIPAY_IMPORT / SYSTEM；旧记录为空'");
        changeColumns.put("relatedChangeId",
                "BIGINT DEFAULT NULL COMMENT '审计说明指向的原始留痕主键'");
        changeColumns.put("replayOrder",
                "BIGINT DEFAULT NULL COMMENT '回放稳定排序键，等价账单替换沿用原买入实际排序键；为空按默认规则推算'");
        REQUIRED_COLUMNS.put("holding_change", changeColumns);

        Map<String, String> varietyColumns = new LinkedHashMap<>();
        varietyColumns.put("dividendMethod",
                "VARCHAR(16) NOT NULL DEFAULT 'CASH' COMMENT '分红方式 CASH 现金分红 / REINVEST 红利再投'");
        varietyColumns.put("dividendOverrides",
                "VARCHAR(1024) DEFAULT NULL COMMENT '逐次除息的分红方式覆盖，JSON：日期到 CASH/REINVEST'");
        REQUIRED_COLUMNS.put("variety", varietyColumns);

        Map<String, String> sendColumns = new LinkedHashMap<>();
        sendColumns.put("everSucceeded",
                "TINYINT(1) NOT NULL DEFAULT 0 COMMENT '该时点是否曾至少成功投递一次'");
        sendColumns.put("attemptCount", "INT NOT NULL DEFAULT 0 COMMENT '投递尝试次数'");
        sendColumns.put("lastAttemptContentPath", "VARCHAR(255) DEFAULT NULL COMMENT '最近一次投递尝试的正文路径'");
        REQUIRED_COLUMNS.put("send_record", sendColumns);
    }

    @Resource
    private JdbcTemplate jdbcTemplate;

    /**
     * 逐表补齐缺失列并把该放开可空的列改回可空，只加列不改语义，可重复执行
     *
     * @param args 启动参数
     */
    @Override
    public void run(ApplicationArguments args) {
        REQUIRED_COLUMNS.forEach(this::upgrade);
        NULLABLE_COLUMNS.forEach(this::relaxNotNull);
    }

    /**
     * 补齐一张表的缺失列，缺失时才执行 ALTER
     *
     * @param table   表名
     * @param columns 列名到列定义
     */
    private void upgrade(String table, Map<String, String> columns) {
        if (!tableExists(table)) {
            return;
        }
        columns.forEach((column, definition) -> {
            if (columnExists(table, column)) {
                return;
            }
            // 旧表补列只能走 ALTER，MySQL 8 不支持 ADD COLUMN IF NOT EXISTS
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            log.info("表结构升级：{}.{} 已补齐", table, column);
        });
    }

    /**
     * 把指定列改为可空，混合型无点估计时必须有地方放 null
     *
     * @param table   表名
     * @param columns 列名
     */
    private void relaxNotNull(String table, List<String> columns) {
        if (!tableExists(table)) {
            return;
        }
        for (String column : columns) {
            if (!columnExists(table, column) || isNullable(table, column)) {
                continue;
            }
            jdbcTemplate.execute("ALTER TABLE " + table + " MODIFY COLUMN " + column + " DECIMAL(12, 6) DEFAULT NULL");
            log.info("表结构升级：{}.{} 已改为可空", table, column);
        }
    }

    /**
     * 查询 information_schema 判断表是否存在
     *
     * @param table 表名
     * @return 存在返回 true
     */
    private boolean tableExists(String table) {
        List<Integer> rows = jdbcTemplate.queryForList(
                "select 1 from information_schema.tables where table_schema = database() and table_name = ?",
                Integer.class, table);
        return !rows.isEmpty();
    }

    /**
     * 查询 information_schema 判断列是否存在
     *
     * @param table  表名
     * @param column 列名
     * @return 存在返回 true
     */
    private boolean columnExists(String table, String column) {
        List<Integer> rows = jdbcTemplate.queryForList(
                "select 1 from information_schema.columns where table_schema = database()"
                        + " and table_name = ? and column_name = ?",
                Integer.class, table, column);
        return !rows.isEmpty();
    }

    /**
     * 查询 information_schema 判断列是否已可空
     *
     * @param table  表名
     * @param column 列名
     * @return 可空返回 true
     */
    private boolean isNullable(String table, String column) {
        List<String> rows = jdbcTemplate.queryForList(
                "select is_nullable from information_schema.columns where table_schema = database()"
                        + " and table_name = ? and column_name = ?",
                String.class, table, column);
        return !rows.isEmpty() && "YES".equalsIgnoreCase(rows.get(0));
    }
}
