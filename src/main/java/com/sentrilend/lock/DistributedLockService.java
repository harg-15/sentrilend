package com.sentrilend.lock;

/**
 * A short-lived, advisory lock across application instances, keyed by an
 * arbitrary string. Advisory: nothing that depends on correctness should
 * rely on this alone — the database's own unique constraint remains the
 * actual guarantee wherever this lock is used. This is purely a fast-path
 * optimization that avoids sending a doomed-to-fail insert to the database
 * when another concurrent caller is already processing the same event.
 */
public interface DistributedLockService {

    /**
     * @param key       identifies what's being locked (e.g. a repayment
     *                  fingerprint) — same key across instances contends
     *                  for the same lock.
     * @param waitMs    how long to wait to acquire the lock before giving up.
     * @param leaseMs   safety-net expiry: the lock is released automatically
     *                  after this long even if unlock() is never called,
     *                  e.g. if the holder crashes.
     * @return true if the lock was acquired (caller must call unlock()),
     *         false if another holder had it for the whole wait window.
     */
    boolean tryLock(String key, long waitMs, long leaseMs);

    /**
     * Releases a lock this caller holds. Safe to call even if tryLock
     * returned false or the lease already expired — Redisson's RLock
     * treats an already-released/expired unlock as a no-op rather than an
     * error, and callers here always call it from a finally block without
     * checking who currently holds it.
     */
    void unlock(String key);
}
