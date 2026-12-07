package com.lilac.domain.dto.holding;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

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
     * 是否以账单为准，先删掉本次涉及基金的手工录入记录（无交易号）再导入
     *
     * <p>手工录入的是聚合笔、账单是明细笔，两者无法按交易号配对，不删只会重复计入。</p>
     */
    private Boolean replaceManual;

    private static final long serialVersionUID = 1L;
}
