package com.sentrilend.lock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RedisDistributedLockServiceTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RLock rLock;

    private RedisDistributedLockService lockService;

    private void wireLock() {
        when(redissonClient.getLock(anyString())).thenReturn(rLock);
        lockService = new RedisDistributedLockService(redissonClient);
    }

    @Test
    void tryLock_acquired_returnsTrue() throws InterruptedException {
        wireLock();
        when(rLock.tryLock(200L, 5000L, TimeUnit.MILLISECONDS)).thenReturn(true);

        boolean acquired = lockService.tryLock("installment:1:txn-1", 200, 5000);

        assertThat(acquired).isTrue();
        verify(redissonClient).getLock("sentrilend:lock:installment:1:txn-1");
    }

    @Test
    void tryLock_contended_returnsFalse() throws InterruptedException {
        wireLock();
        when(rLock.tryLock(200L, 5000L, TimeUnit.MILLISECONDS)).thenReturn(false);

        boolean acquired = lockService.tryLock("installment:1:txn-1", 200, 5000);

        assertThat(acquired).isFalse();
    }

    @Test
    void tryLock_interrupted_returnsFalseAndRestoresInterruptFlag() throws InterruptedException {
        wireLock();
        when(rLock.tryLock(anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenThrow(new InterruptedException());

        boolean acquired = lockService.tryLock("installment:1:txn-1", 200, 5000);

        assertThat(acquired).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        Thread.interrupted(); // clear the flag so it doesn't leak into other tests
    }

    @Test
    void unlock_whenHeldByThisThread_releasesIt() {
        wireLock();
        when(rLock.isHeldByCurrentThread()).thenReturn(true);

        lockService.unlock("installment:1:txn-1");

        verify(rLock).unlock();
    }

    @Test
    void unlock_whenNotHeldByThisThread_doesNothing() {
        wireLock();
        when(rLock.isHeldByCurrentThread()).thenReturn(false);

        lockService.unlock("installment:1:txn-1");

        verify(rLock, never()).unlock();
    }
}
