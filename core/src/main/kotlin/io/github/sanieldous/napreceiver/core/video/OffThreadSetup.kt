package io.github.sanieldous.napreceiver.core.video

import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Issue #180, F5a: sets up and releases things (video decoders) on a worker thread of its own, so
 * that a slow or stuck one never holds the thread that asks for them (the playback thread, which
 * also feeds the sound).
 *
 * [take] hands over an item for [key], set up by `create` on the worker. The caller waits at most
 * [quickWaitMs] for a new set-up; one that takes longer goes on by itself, [take] throws
 * [StillSettingUp], [busy] is true until it is done, and a later [take] with an equal key gets it
 * without waiting. While a set-up runs, every [take] throws [StillSettingUp]: one at a time. A
 * set-up done for another key, or one no longer wanted ([cancel]), is released on the worker. An
 * error of `create` comes out of the [take] that waits for it, or of the next one.
 *
 * [release] runs the release of an item on the worker and waits for it at most a given time. The
 * worker runs everything in the order it was handed over: an item is always released before the
 * next set-up starts, so a surface is never given to two decoders at once.
 *
 * Only one thread calls in. [clock] gives milliseconds, for [busyForMs].
 */
public class OffThreadSetup<K : Any, T : Any>(
    private val releaseItem: (T) -> Unit,
    private val quickWaitMs: Long = QUICK_WAIT_MS,
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MS },
    private val worker: ExecutorService = newWorker(),
) {
    private class Setup<K, T>(val key: K, val future: Future<T>, val startedAtMs: Long)

    private var pending: Setup<K, T>? = null

    /** Whether a set-up runs on the worker. */
    public fun busy(): Boolean = pending?.future?.isDone == false

    /** How long the set-up under way has run; null while none runs. */
    public fun busyForMs(): Long? = pending?.takeIf { !it.future.isDone }?.let { clock() - it.startedAtMs }

    /** How long the last set-up that [take] handed over took. */
    public var lastSetupMs: Long = 0
        private set

    /** Whether the last item [take] handed over had been set up while the caller did not wait. */
    public var lastWasLate: Boolean = false
        private set

    public fun take(key: K, create: () -> T): T {
        val current = pending
        if (current != null && !current.future.isDone) throw StillSettingUp()
        val setup = if (current != null && current.key == key) {
            current
        } else {
            current?.let(::discard)
            Setup(key, worker.submit<T> { create() }, clock()).also { pending = it }
        }
        val late = setup === current
        return try {
            val item = setup.future.get(if (late) 0 else quickWaitMs, TimeUnit.MILLISECONDS)
            pending = null
            lastSetupMs = clock() - setup.startedAtMs
            lastWasLate = late
            item
        } catch (e: TimeoutException) {
            throw StillSettingUp()
        } catch (e: ExecutionException) {
            pending = null
            val cause = e.cause
            throw cause as? Exception ?: IOException("set-up failed", cause)
        }
    }

    /** Nothing is wanted for now: a set-up under way or done and not taken goes, on the worker. */
    public fun cancel() {
        pending?.let(::discard)
    }

    /**
     * Releases [item] on the worker, after everything handed over before; waits at most [waitMs].
     * True if it was released in that time, false if the release goes on by itself (or failed).
     */
    public fun release(item: T, waitMs: Long): Boolean {
        val done = worker.submit<Boolean> { runCatching { releaseItem(item) }.isSuccess }
        return try {
            done.get(waitMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            false
        } catch (e: ExecutionException) {
            false
        }
    }

    private fun discard(setup: Setup<K, T>) {
        pending = null
        worker.execute { runCatching { releaseItem(setup.future.get()) } }
    }

    /** No item yet, and no error: a set-up is still under way. */
    public class StillSettingUp : IOException("still being set up")

    public companion object {
        /** The longest the caller waits for a new set-up. */
        public const val QUICK_WAIT_MS: Long = 100

        private const val NANOS_PER_MS = 1_000_000L
        private const val IDLE_S = 10L

        /** One thread, which ends when idle. */
        public fun newWorker(name: String = "off-thread set-up"): ExecutorService =
            ThreadPoolExecutor(0, 1, IDLE_S, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
                Thread(task, name).apply { isDaemon = true }
            }

        private const val MAX_CAUSES = 10

        /** Whether [error], or one of its causes, says that a set-up is still under way. */
        public fun stillSettingUp(error: Throwable): Boolean =
            generateSequence(error) { it.cause.takeIf { cause -> cause !== it } }.take(MAX_CAUSES).any { it is StillSettingUp }
    }
}
