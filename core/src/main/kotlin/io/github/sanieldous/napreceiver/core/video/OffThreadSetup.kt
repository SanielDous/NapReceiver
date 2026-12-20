package io.github.sanieldous.napreceiver.core.video

import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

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
 * error of `create` comes out of the [take] that waits for it, or of the next one. A set-up asked
 * for while a release still runs on the worker is queued behind it, and [take] throws
 * [StillSettingUp] at once, without waiting: the release may take long.
 *
 * [release] runs the release of an item on the worker and waits for it at most a given time; it
 * tells whether the release was done, threw, still runs or the wait was interrupted. The
 * worker runs everything in the order it was handed over: an item is always released before the
 * next set-up starts, so a surface is never given to two decoders at once.
 *
 * Issue #217: the waits of [take] and [release] together stay within [budget]: a wait that would
 * go beyond it is cut short, down to none, and what is not waited for goes on by itself as above.
 * [afterWork] runs something on the worker once everything handed over before is done.
 *
 * Only one thread calls in, the playback thread; [afterWork] alone may also be called from another
 * (the main thread, when the service ends, after the player is released). [clock] gives
 * milliseconds, for [busyForMs].
 */
public class OffThreadSetup<K : Any, T : Any>(
    private val releaseItem: (T) -> Unit,
    private val quickWaitMs: Long = QUICK_WAIT_MS,
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MS },
    private val worker: ExecutorService = newWorker(),
    private val budget: WaitBudget? = null,
) {
    private class Setup<K, T>(val key: K, val future: Future<T>, val startedAtMs: Long)

    private class Release(val future: Future<*>, val startedAtMs: Long)

    private var pending: Setup<K, T>? = null

    /** The last release handed to the worker; the worker runs one thing at a time, so it is the one that ends last. */
    private var lastRelease: Release? = null

    /** Whether a release runs on the worker, or waits there. */
    public fun releasing(): Boolean = lastRelease?.future?.isDone == false

    /** How long ago the release under way was handed to the worker; null while none runs. */
    public fun releasingForMs(): Long? = lastRelease?.takeIf { !it.future.isDone }?.let { clock() - it.startedAtMs }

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
            val behindRelease = releasing()
            current?.let(::discard)
            val started = Setup(key, worker.submit<T> { create() }, clock()).also { pending = it }
            // A release before it may take long: no wait for this one, a later take gets it.
            if (behindRelease) throw StillSettingUp()
            started
        }
        val late = setup === current
        val waitMs = if (late) 0 else budget?.allowance(quickWaitMs) ?: quickWaitMs
        val waitStarted = System.nanoTime()
        return try {
            val item = setup.future.get(waitMs, TimeUnit.MILLISECONDS)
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
        } finally {
            budget?.spend((System.nanoTime() - waitStarted) / NANOS_PER_MS, grantedMs = waitMs)
        }
    }

    /** Nothing is wanted for now: a set-up under way or done and not taken goes, on the worker. */
    public fun cancel() {
        pending?.let(::discard)
    }

    /**
     * Releases [item] on the worker, after everything handed over before; waits at most [waitMs].
     * An interrupt of the wait is kept on the calling thread; the release goes on.
     */
    public fun release(item: T, waitMs: Long): Released {
        val done = worker.submit<Throwable?> { runCatching { releaseItem(item) }.exceptionOrNull() }
        lastRelease = Release(done, clock())
        val allowedMs = budget?.allowance(waitMs) ?: waitMs
        val waitStarted = System.nanoTime()
        return try {
            done.get(allowedMs, TimeUnit.MILLISECONDS)?.let { Released.Failed(it) } ?: Released.Done
        } catch (e: TimeoutException) {
            when {
                allowedMs <= 0 -> Released.NotWaited
                allowedMs < waitMs -> Released.CutShort(allowedMs)
                else -> Released.StillRunning
            }
        } catch (e: ExecutionException) {
            Released.Failed(e.cause ?: e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Released.Interrupted
        } finally {
            budget?.spend((System.nanoTime() - waitStarted) / NANOS_PER_MS, grantedMs = allowedMs)
        }
    }

    /**
     * Runs [action] on the worker once everything handed over before is done (a release that runs
     * there, a set-up), without waiting for it. A release that hangs holds it back as long. An
     * error of [action] goes to [onError], on the worker.
     */
    public fun afterWork(onError: (Throwable) -> Unit = {}, action: () -> Unit) {
        worker.submit { runCatching(action).onFailure(onError) }
    }

    /**
     * The release of [item] as a function of the time to wait, which releases it once: a second
     * call does nothing and gives [Released.AlreadyReleased]. Media3 may release an adapter twice.
     */
    public fun releaseOnce(item: T): (Long) -> Released {
        val released = AtomicBoolean(false)
        return { waitMs -> if (released.compareAndSet(false, true)) release(item, waitMs) else Released.AlreadyReleased }
    }

    /** How a [release] went, within the time the caller waited. */
    public sealed class Released {
        /** Released in time. */
        public object Done : Released()

        /** The release threw [error]; the item is gone as far as this class goes. */
        public class Failed(public val error: Throwable) : Released()

        /** Still running on the worker when the wait ended; it goes on by itself. */
        public object StillRunning : Released()

        /**
         * Issue #217: still running after [waitedMs], less than asked, as the other waits had used
         * most of the [budget]; it goes on by itself.
         */
        public class CutShort(public val waitedMs: Long) : Released()

        /**
         * Issue #217: not waited for at all, as the other waits had used the whole [budget]; it
         * goes on by itself.
         */
        public object NotWaited : Released()

        /** The wait of the caller was interrupted (the flag is set again); the release goes on. */
        public object Interrupted : Released()

        /** Released before ([releaseOnce]); nothing was done. */
        public object AlreadyReleased : Released()
    }

    private fun discard(setup: Setup<K, T>) {
        pending = null
        val done = worker.submit { runCatching { releaseItem(setup.future.get()) } }
        lastRelease = Release(done, clock())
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
