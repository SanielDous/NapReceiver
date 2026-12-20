package io.github.sanieldous.napreceiver.core.video

import kotlin.test.Test
import kotlin.test.assertEquals

class WaitBudgetTest {

    private var now = 0L
    private val budget = WaitBudget(budgetMs = 150, windowMs = 500, clock = { now })

    @Test
    fun `a lone wait gets its whole bound`() {
        assertEquals(100L, budget.allowance(100))
        assertEquals(150L, budget.allowance(150))
    }

    @Test
    fun `waits that follow each other share the budget, down to no wait at all`() {
        // A release waited its whole 150 ms: the set-up right after it does not wait.
        budget.spend(150)
        assertEquals(0L, budget.allowance(100))
        // A release of 120 ms leaves 30 ms for the set-up.
        now = 1_000
        budget.spend(120)
        assertEquals(30L, budget.allowance(100))
        budget.spend(30)
        assertEquals(0L, budget.allowance(150))
    }

    @Test
    fun `the budget comes back once the waits lie a window back`() {
        budget.spend(150)
        now = 499
        assertEquals(0L, budget.allowance(100))
        now = 500
        assertEquals(100L, budget.allowance(100))
    }

    @Test
    fun `waits of no time cost nothing`() {
        budget.spend(0)
        budget.spend(-5)
        assertEquals(150L, budget.allowance(150))
    }
}
