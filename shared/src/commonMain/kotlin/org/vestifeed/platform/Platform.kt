package org.vestifeed.platform

import kotlinx.coroutines.CoroutineDispatcher

/**
 * The dispatcher for blocking IO. On the JVM and Android it is the dedicated IO
 * pool; a single-threaded web target uses the default dispatcher.
 */
expect val ioDispatcher: CoroutineDispatcher

/**
 * A reentrant mutual-exclusion lock, the common stand-in for the platform's own
 * lock. The JVM and Android use a `ReentrantLock`; the single-threaded web
 * target needs no real locking beyond a depth counter.
 *
 * Reentrancy is scoped to the *thread* that took the lock, which is why this
 * type is only used for non-suspending critical sections: holding it across a
 * suspension point would let the coroutine resume on another thread and unlock
 * a lock it does not own (see
 * [org.vestifeed.db.LockingSQLiteConnection.transaction]).
 */
expect class PlatformLock() {
    fun lock()
    fun unlock()
    fun isHeldByCurrentThread(): Boolean
}
