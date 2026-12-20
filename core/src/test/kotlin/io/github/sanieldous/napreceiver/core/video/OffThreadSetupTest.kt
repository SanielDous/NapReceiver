package io.github.sanieldous.napreceiver.core.video

import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OffThreadSetupTest {

    /** What happened on the worker, in order. */
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var now = 0L
    private val worker = OffThreadSetup.newWorker("test worker")
    private val setup = OffThreadSetup<String, String>(
        releaseItem = { events += "released $it" },
        quickWaitMs = QUICK_MS,
        clock = { now },
        worker = worker,
    )

    @AfterTest
    fun tearDown() {
        worker.shutdownNow()
    }

    /** A set-up that waits for [gate] before it gives [item]. */
    private fun gated(item: String, gate: CountDownLatch): () -> String = {
        gate.await(LONG_S, TimeUnit.SECONDS)
        events += "created $item"
        item
    }

    /** Waits until the worker has done everything handed over so far. */
    private fun drain() {
        worker.submit {}.get(LONG_S, TimeUnit.SECONDS)
    }

    @Test
    fun `a quick set-up is handed over at once`() {
        assertEquals("a", setup.take("k") { "a" })
        assertFalse(setup.busy())
    }

    @Test
    fun `a slow set-up goes on by itself and is picked up later without waiting`() {
        val gate = CountDownLatch(1)
        assertFailsWith<OffThreadSetup.StillSettingUp> { setup.take("k", gated("a", gate)) }
        assertTrue(setup.busy())
        now = 7_000
        assertEquals(7_000L, setup.busyForMs())
        // One at a time: any key, while it runs.
        assertFailsWith<OffThreadSetup.StillSettingUp> { setup.take("other") { "b" } }
        gate.countDown()
        drain()
        assertFalse(setup.busy())
        assertEquals(null, setup.busyForMs())
        assertEquals("a", setup.take("k") { error("not set up twice") })
        assertTrue(setup.lastWasLate)
        assertEquals(7_000L, setup.lastSetupMs)
        assertEquals(listOf("created a"), events)
    }

    @Test
    fun `a set-up done for another key is released on the worker before the next one is created`() {
        val gate = CountDownLatch(1)
        assertFailsWith<OffThreadSetup.StillSettingUp> { setup.take("old surface", gated("a", gate)) }
        gate.countDown()
        drain()
        assertEquals("b", setup.take("new surface") { events += "created b"; "b" })
        assertEquals(listOf("created a", "released a", "created b"), events)
    }

    @Test
    fun `a set-up that fails after the quick wait fails the next take`() {
        val gate = CountDownLatch(1)
        assertFailsWith<OffThreadSetup.StillSettingUp> {
            setup.take("k") {
                gate.await(LONG_S, TimeUnit.SECONDS)
                throw IOException("no decoder free")
            }
        }
        gate.countDown()
        drain()
        val error = assertFailsWith<IOException> { setup.take("k") { "never" } }
        assertEquals("no decoder free", error.message)
        assertFalse(OffThreadSetup.stillSettingUp(error))
        // And the next take sets up anew.
        assertEquals("b", setup.take("k") { "b" })
    }

    @Test
    fun `a set-up cancelled in flight is released once it is done, and before the next one`() {
        val gate = CountDownLatch(1)
        assertFailsWith<OffThreadSetup.StillSettingUp> { setup.take("k", gated("a", gate)) }
        // The session ends, or the decoder is no longer wanted, while it is set up.
        setup.cancel()
        assertFalse(setup.busy())
        // The next set-up queues behind the old one and its release, and is not done in time.
        assertFailsWith<OffThreadSetup.StillSettingUp> {
            setup.take("k") {
                events += "created b"
                "b"
            }
        }
        gate.countDown()
        drain()
        assertEquals(listOf("created a", "released a", "created b"), events)
        assertEquals("b", setup.take("k") { error("not set up twice") })
    }

    @Test
    fun `a release runs on the worker, after what came before, and is waited for at most its time`() {
        val gate = CountDownLatch(1)
        assertFailsWith<OffThreadSetup.StillSettingUp> { setup.take("k", gated("a", gate)) }
        // The worker is still busy: the release waits behind the set-up and is not done in time.
        assertSame(OffThreadSetup.Released.StillRunning, setup.release("old", waitMs = 50))
        gate.countDown()
        drain()
        assertEquals(listOf("created a", "released old"), events)
        assertSame(OffThreadSetup.Released.Done, setup.release("a", waitMs = LONG_S * 1_000))
        assertEquals(listOf("created a", "released old", "released a"), events)
    }

    @Test
    fun `a release that hangs does not hold the caller, and the next set-up waits behind it`() {
        val gate = CountDownLatch(1)
        val hanging = OffThreadSetup<String, String>(
            releaseItem = { gate.await(LONG_S, TimeUnit.SECONDS); events += "released $it" },
            quickWaitMs = QUICK_MS,
            worker = worker,
        )
        val started = System.nanoTime()
        assertSame(OffThreadSetup.Released.StillRunning, hanging.release("a", waitMs = 50))
        assertTrue(hanging.releasing())
        assertTrue((System.nanoTime() - started) / 1_000_000 < LONG_S * 1_000)
        assertFailsWith<OffThreadSetup.StillSettingUp> { hanging.take("k") { events += "created b"; "b" } }
        assertTrue(hanging.busy())
        gate.countDown()
        drain()
        assertEquals(listOf("released a", "created b"), events)
        assertSame("b", hanging.take("k") { "never" })
    }

    @Test
    fun `a set-up asked for while a release runs is queued and does not wait`() {
        val gate = CountDownLatch(1)
        val slow = OffThreadSetup<String, String>(
            releaseItem = { gate.await(LONG_S, TimeUnit.SECONDS); events += "released $it" },
            // Far longer than the test may take: a take that waited would show.
            quickWaitMs = LONG_S * 1_000,
            clock = { now },
            worker = worker,
        )
        assertSame(OffThreadSetup.Released.StillRunning, slow.release("a", waitMs = 10))
        now = 6_000
        assertEquals(6_000L, slow.releasingForMs())
        val started = System.nanoTime()
        assertFailsWith<OffThreadSetup.StillSettingUp> { slow.take("k") { events += "created b"; "b" } }
        assertTrue((System.nanoTime() - started) / 1_000_000 < LONG_S * 1_000 / 2)
        assertTrue(slow.busy())
        gate.countDown()
        drain()
        assertFalse(slow.releasing())
        assertEquals(null, slow.releasingForMs())
        assertEquals("b", slow.take("k") { error("not set up twice") })
        assertTrue(slow.lastWasLate)
        assertEquals(listOf("released a", "created b"), events)
    }

    @Test
    fun `a take while a set-up is under way does not wait`() {
        val gate = CountDownLatch(1)
        // A quick wait far longer than the bound below: a take that waited would show.
        val slow = OffThreadSetup<String, String>(
            releaseItem = { events += "released $it" },
            quickWaitMs = MEANT_WAIT_MS,
            worker = worker,
        )
        // The first take waits its quick wait, then the set-up goes on by itself.
        assertFailsWith<OffThreadSetup.StillSettingUp> { slow.take("k", gated("a", gate)) }
        // Any take while it runs: no wait at all.
        val started = System.nanoTime()
        assertFailsWith<OffThreadSetup.StillSettingUp> { slow.take("k") { "b" } }
        assertTrue((System.nanoTime() - started) / 1_000_000 < NO_WAIT_MS)
        gate.countDown()
        drain()
    }

    @Test
    fun `a release and the set-up after it share one budget of waits`() {
        val releaseGate = CountDownLatch(1)
        val setupGate = CountDownLatch(1)
        val budget = WaitBudget(budgetMs = 150, windowMs = 500, clock = { now })
        val budgeted = OffThreadSetup<String, String>(
            releaseItem = { releaseGate.await(LONG_S, TimeUnit.SECONDS); events += "released $it" },
            quickWaitMs = MEANT_WAIT_MS,
            clock = { now },
            worker = worker,
            budget = budget,
        )
        // The release waits its whole 150 ms and goes on beside.
        assertSame(OffThreadSetup.Released.StillRunning, budgeted.release("a", waitMs = 150))
        // It ends before the set-up is asked for: the set-up is not behind a release, which would
        // also keep it from waiting.
        releaseGate.countDown()
        drain()
        assertFalse(budgeted.releasing())
        // The set-up right after it does not wait at all, though it is not done at once.
        val started = System.nanoTime()
        assertFailsWith<OffThreadSetup.StillSettingUp> { budgeted.take("k", gated("b", setupGate)) }
        assertTrue((System.nanoTime() - started) / 1_000_000 < NO_WAIT_MS)
        // A further release in the window is not waited for either, and says so.
        assertSame(OffThreadSetup.Released.NotWaited, budgeted.release("c", waitMs = 150))
        assertEquals(150L, budget.mostGrantedMs)
        setupGate.countDown()
        drain()
    }

    @Test
    fun `a set-up with part of the budget left waits that part, then goes on by itself`() {
        val gate = CountDownLatch(1)
        val budget = WaitBudget(budgetMs = 150, windowMs = 500, clock = { now })
        val budgeted = OffThreadSetup<String, String>(
            releaseItem = { events += "released $it" },
            quickWaitMs = MEANT_WAIT_MS,
            worker = worker,
            budget = budget,
        )
        // Other waits used 120 ms just before: 30 ms are left of the budget.
        budget.spend(120)
        val started = System.nanoTime()
        assertFailsWith<OffThreadSetup.StillSettingUp> { budgeted.take("k", gated("a", gate)) }
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(waitedMs in 25 until NO_WAIT_MS, "waited $waitedMs ms")
        // 120 and what the wait counted, at most its grant of 30 (a timer may end a hair early).
        assertTrue(budget.mostGrantedMs in 140..150, "granted ${budget.mostGrantedMs} ms")
        gate.countDown()
        drain()
        assertEquals("a", budgeted.take("k") { error("not set up twice") })
    }

    @Test
    fun `a release after a set-up that waited gets what the set-up left`() {
        val setupGate = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)
        val budget = WaitBudget(budgetMs = 150, windowMs = 500, clock = { now })
        val budgeted = OffThreadSetup<String, String>(
            releaseItem = { releaseGate.await(LONG_S, TimeUnit.SECONDS); events += "released $it" },
            quickWaitMs = QUICK_MS,
            worker = worker,
            budget = budget,
        )
        // The set-up waits its whole 100 ms and goes on by itself.
        assertFailsWith<OffThreadSetup.StillSettingUp> { budgeted.take("k", gated("a", setupGate)) }
        setupGate.countDown()
        drain()
        // The decoder fails at once and goes: its release gets what the set-up's real wait left,
        // at most 50 ms (less if the set-up's thread woke late).
        val result = budgeted.release("old", waitMs = 150)
        assertTrue(result is OffThreadSetup.Released.CutShort, "$result")
        assertTrue(result.waitedMs in 1..50, "waited ${result.waitedMs} ms")
        assertTrue(budget.mostGrantedMs in 100..150, "granted ${budget.mostGrantedMs} ms")
        releaseGate.countDown()
        drain()
    }

    @Test
    fun `an error of work after the releases is told`() {
        val errors = mutableListOf<Throwable>()
        setup.afterWork(onError = { synchronized(errors) { errors += it } }) { error("closed twice") }
        drain()
        assertEquals("closed twice", synchronized(errors) { errors.single().message })
    }

    @Test
    fun `a release with part of the budget left waits that part and says how long`() {
        val gate = CountDownLatch(1)
        val budget = WaitBudget(budgetMs = 150, windowMs = 500, clock = { now })
        val budgeted = OffThreadSetup<String, String>(
            releaseItem = { gate.await(LONG_S, TimeUnit.SECONDS); events += "released $it" },
            worker = worker,
            budget = budget,
        )
        // Another wait used 100 ms of the budget just before.
        budget.spend(100)
        val result = budgeted.release("a", waitMs = 150)
        assertTrue(result is OffThreadSetup.Released.CutShort, "$result")
        assertEquals(50L, result.waitedMs)
        gate.countDown()
        drain()
        assertEquals(listOf("released a"), events)
    }

    @Test
    fun `work after the release runs once the release is done, without waiting for it`() {
        val gate = CountDownLatch(1)
        val slow = OffThreadSetup<String, String>(
            releaseItem = { gate.await(LONG_S, TimeUnit.SECONDS); events += "released $it" },
            worker = worker,
        )
        assertSame(OffThreadSetup.Released.StillRunning, slow.release("a", waitMs = 10))
        val started = System.nanoTime()
        slow.afterWork { events += "surface closed" }
        assertTrue((System.nanoTime() - started) / 1_000_000 < NO_WAIT_MS)
        assertEquals(emptyList(), events.toList())
        gate.countDown()
        drain()
        assertEquals(listOf("released a", "surface closed"), events)
    }

    @Test
    fun `a release that throws is told apart from one that takes long`() {
        val failing = OffThreadSetup<String, String>(
            releaseItem = { throw IllegalStateException("codec gone") },
            worker = worker,
        )
        val result = failing.release("a", waitMs = LONG_S * 1_000)
        assertTrue(result is OffThreadSetup.Released.Failed)
        assertEquals("codec gone", result.error.message)
    }

    @Test
    fun `an interrupted wait for a release keeps the flag and lets the release go on`() {
        val gate = CountDownLatch(1)
        val slow = OffThreadSetup<String, String>(
            releaseItem = { gate.await(LONG_S, TimeUnit.SECONDS); events += "released $it" },
            worker = worker,
        )
        Thread.currentThread().interrupt()
        try {
            assertSame(OffThreadSetup.Released.Interrupted, slow.release("a", waitMs = LONG_S * 1_000))
            assertTrue(Thread.interrupted())
        } finally {
            Thread.interrupted()
        }
        gate.countDown()
        drain()
        assertEquals(listOf("released a"), events)
    }

    @Test
    fun `an item is released once, however often it is asked`() {
        val release = setup.releaseOnce("a")
        assertSame(OffThreadSetup.Released.Done, release(LONG_S * 1_000))
        assertSame(OffThreadSetup.Released.AlreadyReleased, release(LONG_S * 1_000))
        drain()
        assertEquals(listOf("released a"), events)
    }

    @Test
    fun `still setting up is found in a cause`() {
        val wrapped = IllegalStateException("renderer", RuntimeException("init", OffThreadSetup.StillSettingUp()))
        assertTrue(OffThreadSetup.stillSettingUp(wrapped))
        assertFalse(OffThreadSetup.stillSettingUp(IllegalStateException("codec")))
    }

    private companion object {
        const val QUICK_MS = 100L
        const val LONG_S = 5L
        /** A wait the code under test would make if it got it wrong: far above [NO_WAIT_MS]. */
        const val MEANT_WAIT_MS = 3_000L

        /** Upper bound for "no wait": wide, for a slow machine. */
        const val NO_WAIT_MS = 1_000L
    }
}
