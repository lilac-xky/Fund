package com.lilac.domain.dto.holding;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 账单批量导入请求，整批在同一事务内按日期顺序回放
 */
@Data
public class HoldingImportRequest implements Serializable {

    /**
     * 待导入的行，服务端会按成交日重新排序，不依赖前端顺序
     */
    private List<HoldingImportRow> rows = new ArrayList<>();

    private static final long serialVersionUID = 1L;
}
