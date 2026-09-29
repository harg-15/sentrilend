package com.sentrilend.lock;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
@Slf4j
public class RedisDistributedLockService implements DistributedLockService {

    private static final String KEY_PREFIX = "sentrilend:lock:";

    private final RedissonClient redissonClient;

    @Override
    public boolean tryLock(String key, long waitMs, long leaseMs) {
        RLock lock = redissonClient.getLock(KEY_PREFIX + key);
        try {
            return lock.tryLock(waitMs, leaseMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while acquiring lock for key {}", key);
            return false;
        }
    }

    @Override
    public void unlock(String key) {
        RLock lock = redissonClient.getLock(KEY_PREFIX + key);
        // Only release if this thread actually holds it — Redisson's RLock
        // throws IllegalMonitorStateException on unlock() by a non-owner
        // (e.g. tryLock returned false, or the lease already expired and
        // another caller has since acquired it). Checking first is what
        // makes this method safe to call unconditionally from a finally
        // block, as documented on DistributedLockService.unlock.
        if (lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }
}
