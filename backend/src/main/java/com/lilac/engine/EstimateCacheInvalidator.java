package com.lilac.engine;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 预估缓存失效器，在业务事务提交后清理全量缓存，回滚时保留原缓存
 */
@Component
public class EstimateCacheInvalidator {

    @Resource
    private EstimateCache estimateCache;

    /**
     * 登记事务提交后的缓存失效；没有事务时立即清理
     */
    public void invalidateAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            estimateCache.advanceVersion();
            return;
        }
        if (TransactionSynchronizationManager.hasResource(this)) {
            return;
        }
        // 同一事务只登记一次，避免批量导入逐笔重复清理
        TransactionSynchronizationManager.bindResource(this, Boolean.TRUE);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            /**
             * 事务成功提交后清理全量预估缓存
             */
            @Override
            public void afterCommit() {
                estimateCache.advanceVersion();
            }

            /**
             * 事务结束后释放登记标记
             *
             * @param status 事务完成状态
             */
            @Override
            public void afterCompletion(int status) {
                if (TransactionSynchronizationManager.hasResource(EstimateCacheInvalidator.this)) {
                    TransactionSynchronizationManager.unbindResource(EstimateCacheInvalidator.this);
                }
            }
        });
    }
}
