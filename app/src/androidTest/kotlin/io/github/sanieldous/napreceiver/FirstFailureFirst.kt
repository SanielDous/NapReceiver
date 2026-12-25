package io.github.sanieldous.napreceiver

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.MultipleFailureException
import org.junit.runners.model.Statement

/**
 * When a test fails and its tear-down fails too, JUnit throws both together, and the report of
 * the instrumentation may show the tear-down's failure in place of the test's own (big run
 * 51793924493: "waiting until the lock screen is gone" hid the failed alarm screen). This rule,
 * outermost, throws the test's own failure with the later ones attached as suppressed, so the
 * report names what the test found. If the test skipped itself (an assumption) and the tear-down
 * failed, the failure is thrown, so that it is not counted as a skip. It changes nothing when only
 * one of them fails.
 */
class FirstFailureFirst : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            try {
                base.evaluate()
            } catch (e: MultipleFailureException) {
                // A skip of the test (an assumption) never hides a failure of the tear-down.
                val first = e.failures.firstOrNull { it !is AssumptionViolatedException } ?: e.failures.first()
                e.failures.filter { it !== first }.forEach { first.addSuppressed(it) }
                throw first
            }
        }
    }
}
