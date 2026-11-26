package com.jaxon.smart_gym.agent.internal.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.jaxon.smart_gym.agent.internal.mapper.WorkoutCatalogLockMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class WorkoutCatalogLockService {

    private static final Long LOCK_ID = 1L;

    private final WorkoutCatalogLockMapper mapper;

    /**
     * 首次接受草稿时使用。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForConfirmation() {
        requireReadCommittedWriteTransaction();

        requireLockRow(mapper.lockShared());
    }

    /**
     * 修改公共目录时使用。
     *
     * 必须在当前维护事务读取、修改目录之前调用。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForMaintenance() {
        requireReadCommittedWriteTransaction();

        requireLockRow(mapper.lockExclusive());
    }

    private void requireReadCommittedWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "目录锁必须在已有事务中使用");
        }

        if (TransactionSynchronizationManager
                .isCurrentTransactionReadOnly()) {
            throw new IllegalStateException(
                    "目录锁必须加入可写事务");
        }

        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();

        if (isolation == null
                || isolation != TransactionDefinition.ISOLATION_READ_COMMITTED) {
            throw new IllegalStateException(
                    "目录复核事务必须明确使用 READ_COMMITTED");
        }
    }

    private void requireLockRow(Long id) {
        if (!LOCK_ID.equals(id)) {
            throw new IllegalStateException(
                    "公共目录锁记录缺失，请检查数据库迁移");
        }
    }

}
