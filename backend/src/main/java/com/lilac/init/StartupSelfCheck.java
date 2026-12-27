package com.lilac.init;

import com.lilac.service.SourceHealthService;
import com.mybatisflex.core.logicdelete.LogicDeleteManager;
import com.mybatisflex.core.logicdelete.impl.DefaultLogicDeleteProcessor;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动自检，确认建表与逻辑删除配置均生效
 */
@Slf4j
@Component
public class StartupSelfCheck implements ApplicationRunner {

    private static final List<String> REQUIRED_TABLES = List.of("variety", "holding", "strategy_param",
            "estimate_error", "estimate_snapshot", "estimate_formal_batch", "estimate_gold_beta", "send_record",
            "fund_catalog", "fund_net_worth", "index_dividend", "source_event");

    @Resource
    private JdbcTemplate jdbcTemplate;

    @Resource
    private SourceHealthService sourceHealthService;

    /**
     * 校验全部业务表均已建好，确认逻辑删除处理器已生效，并清理过期的取数留痕
     *
     * @param args 启动参数
     */
    @Override
    public void run(ApplicationArguments args) {
        checkTables();
        checkLogicDelete();
        purgeSourceEvents();
    }

    /**
     * 清理超过保留期的取数留痕，失败只告警，不能阻断启动
     */
    private void purgeSourceEvents() {
        try {
            int deleted = sourceHealthService.purge();
            if (deleted > 0) {
                log.info("过期取数留痕已清理 {} 条", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("过期取数留痕清理失败：{}", e.getMessage());
        }
    }

    /**
     * 逐张表校验存在性，缺失时抛出异常中断启动
     */
    private void checkTables() {
        List<String> missing = REQUIRED_TABLES.stream()
                .filter(table -> !tableExists(table))
                .toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("业务表缺失，请检查 spring.sql.init 与 db/schema.sql：" + missing);
        }
        log.info("数据表自检通过，共 {} 张", REQUIRED_TABLES.size());
    }

    /**
     * 校验逻辑删除处理器，配置漂移会导致删除退化为物理删除
     */
    private void checkLogicDelete() {
        if (!(LogicDeleteManager.getProcessor() instanceof DefaultLogicDeleteProcessor)) {
            throw new IllegalStateException("逻辑删除处理器异常: " + LogicDeleteManager.getProcessor());
        }
        log.info("逻辑删除自检通过");
    }

    /**
     * 查询 information_schema 判断表是否存在
     *
     * @param tableName 表名
     * @return 存在返回 true
     */
    private boolean tableExists(String tableName) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema = database() and table_name = ?",
                Integer.class, tableName);
        return count != null && count > 0;
    }
}
