package com.lilac.service.support;

import com.lilac.domain.dto.holding.HoldingImportRow;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 账单导入分组器，负责排序、转换配对分组与组展示名，不访问数据库
 */
@Component
public class HoldingImportGrouper {

    private static final Map<String, Integer> ACTION_ORDER = Map.of(
            "BUY", 0,
            "CONVERT_IN", 0,
            "CONVERT", 1,
            "SELL", 1);

    private static final String CONVERT_IN_SUFFIX = "#IN";

    /**
     * 按成交日升序、同日先建仓后扣减排序，不依赖前端传参顺序
     *
     * @param rows 原始行
     * @return 排序后的行
     */
    public List<HoldingImportRow> sortForReplay(List<HoldingImportRow> rows) {
        List<HoldingImportRow> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator
                .comparing((HoldingImportRow row) -> row.getTradeDate() == null
                        ? LocalDate.MAX : row.getTradeDate())
                .thenComparing(row -> ACTION_ORDER.getOrDefault(
                        row.getAction() == null ? "" : row.getAction().toUpperCase(), 2))
                .thenComparing(row -> row.getSeq() == null ? Integer.MAX_VALUE : row.getSeq()));
        return sorted;
    }

    /**
     * 按基金把行分组，转换的转出与转入两侧算作同一组，一起成功或一起跳过
     *
     * @param rows 已排序的行
     * @return 分组结果，组内保持排序后的顺序
     */
    public List<List<HoldingImportRow>> groupByFund(List<HoldingImportRow> rows) {
        Map<String, String> parent = new HashMap<>();
        Map<String, String> convertPair = new HashMap<>();
        for (HoldingImportRow row : rows) {
            if (row.getVarietyKey() == null) {
                continue;
            }
            parent.putIfAbsent(row.getVarietyKey(), row.getVarietyKey());
        }
        for (HoldingImportRow row : rows) {
            String action = row.getAction() == null ? "" : row.getAction().toUpperCase();
            if (!"CONVERT".equals(action) && !"CONVERT_IN".equals(action)) {
                continue;
            }
            String base = baseTradeNo(row.getTradeNo());
            if (base == null || base.isBlank() || row.getVarietyKey() == null) {
                continue;
            }
            String other = convertPair.get(base);
            if (other == null) {
                convertPair.put(base, row.getVarietyKey());
                continue;
            }
            union(parent, other, row.getVarietyKey());
        }
        Map<String, List<HoldingImportRow>> grouped = new LinkedHashMap<>();
        for (HoldingImportRow row : rows) {
            String key = row.getVarietyKey() == null ? "?" + row.getSeq() : find(parent, row.getVarietyKey());
            grouped.computeIfAbsent(key, item -> new ArrayList<>()).add(row);
        }
        return new ArrayList<>(grouped.values());
    }

    /**
     * 取一组基金的展示名，多只时用「A → B」表示一次转换
     *
     * @param unit      一组行
     * @param nameByKey 品种主键到名称
     * @return 展示名
     */
    public String labelOf(List<HoldingImportRow> unit, Map<String, String> nameByKey) {
        Set<String> names = new LinkedHashSet<>();
        for (HoldingImportRow row : unit) {
            String name = nameByKey.get(row.getVarietyKey());
            names.add(name == null ? "未识别基金" : name);
        }
        return String.join(" → ", names);
    }

    /**
     * 取交易号的主体，去掉转换转入侧的 #IN 后缀
     *
     * @param tradeNo 交易号
     * @return 主体交易号
     */
    private String baseTradeNo(String tradeNo) {
        if (tradeNo == null) {
            return "";
        }
        int index = tradeNo.indexOf(CONVERT_IN_SUFFIX);
        return index > 0 ? tradeNo.substring(0, index) : tradeNo.strip();
    }

    /**
     * 并查集查找根，带路径压缩
     *
     * @param parent 父指针表
     * @param key    键
     * @return 根
     */
    private String find(Map<String, String> parent, String key) {
        String root = key;
        while (parent.containsKey(root) && !parent.get(root).equals(root)) {
            root = parent.get(root);
        }
        String cursor = key;
        while (parent.containsKey(cursor) && !cursor.equals(root)) {
            String next = parent.get(cursor);
            parent.put(cursor, root);
            cursor = next;
        }
        return root;
    }

    /**
     * 合并两个品种所在的分组
     *
     * @param parent 父指针表
     * @param left   品种一
     * @param right  品种二
     */
    private void union(Map<String, String> parent, String left, String right) {
        String leftRoot = find(parent, left);
        String rightRoot = find(parent, right);
        if (!leftRoot.equals(rightRoot)) {
            parent.put(rightRoot, leftRoot);
        }
    }
}
