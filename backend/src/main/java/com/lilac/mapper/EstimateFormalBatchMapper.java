package com.lilac.mapper;

import com.lilac.domain.entity.EstimateFormalBatch;
import com.mybatisflex.core.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 正式预估批次数据访问
 */
@Mapper
public interface EstimateFormalBatchMapper extends BaseMapper<EstimateFormalBatch> {
}
