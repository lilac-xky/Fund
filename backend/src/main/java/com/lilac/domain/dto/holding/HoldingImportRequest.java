package com.lilac.domain.dto.holding;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 账单批量导入请求，按基金分组在同一事务内按日期顺序回放
 */
@Data
public class HoldingImportRequest implements Serializable {

    /**
     * 待导入的行，服务端会按成交日重新排序，不依赖前端顺序
     */
    private List<HoldingImportRow> rows = new ArrayList<>();

    /**
     * 是否检查账单重叠并替换明确选择的手工记录
     */
    private Boolean replaceManual;

    /**
     * 用户明确选择要替换的手工流水主键；未提供时不得猜测删除
     */
    private List<Long> replaceChangeIds = new ArrayList<>();

    /** 以字符串流水 ID 为键的预览版本 */
    private Map<String, String> replaceChangeRevisions = Map.of();

    /** 原手工流水到账单交易号的显式对应关系，歧义时必须提交 */
    private List<HoldingImportMatch> replaceChangeMatches = new ArrayList<>();

    private static final long serialVersionUID = 1L;
}
