package io.github.kylian1999.shutterbridge.camera

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The camera answers one request at a time. Every request takes this lock, one at a time,
 * so a thumbnail can slip in between two chunks of an import instead of waiting for it to end.
 * Fair: the import does not get the lock back before a waiting thumbnail had its turn.
 */
object CameraIo {
    private val lock = ReentrantLock(true)
    fun <T> locked(block: () -> T): T = lock.withLock(block)
}
