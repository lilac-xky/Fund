package com.lilac.engine;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 预估缓存失效测试，核对事务提交、回滚和同事务重复登记时的清理时机
 */
@ExtendWith(MockitoExtension.class)
class EstimateCacheInvalidatorTest {

    @Mock
    private EstimateCache estimateCache;

    @InjectMocks
    private EstimateCacheInvalidator invalidator;

    /**
     * 清掉每个用例留在线程上的事务同步状态
     */
    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    /**
     * 事务提交前不清理缓存，提交后只清理一次
     */
    @Test
    @DisplayName("事务提交后清理且同事务只登记一次")
    void evictsOnceAfterCommit() {
        beginTransaction();

        invalidator.invalidateAfterCommit();
        invalidator.invalidateAfterCommit();

        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        assertThat(synchronizations).hasSize(1);
        verifyNoInteractions(estimateCache);
        synchronizations.forEach(TransactionSynchronization::afterCommit);
        synchronizations.forEach(item -> item.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        verify(estimateCache, times(1)).advanceVersion();
    }

    /**
     * 事务回滚时不清理缓存
     */
    @Test
    @DisplayName("事务回滚保留原缓存")
    void keepsCacheAfterRollback() {
        beginTransaction();

        invalidator.invalidateAfterCommit();
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(item -> item.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verifyNoInteractions(estimateCache);
    }

    /**
     * 没有事务的普通写入在完成后直接清理缓存
     */
    @Test
    @DisplayName("无事务写入立即清理缓存")
    void evictsImmediatelyWithoutTransaction() {
        invalidator.invalidateAfterCommit();

        verify(estimateCache).advanceVersion();
    }

    /**
     * 开启测试用事务同步上下文
     */
    private void beginTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }
}
