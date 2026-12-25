package io.github.sanieldous.napreceiver

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.MultipleFailureException
import org.junit.runners.model.Statement

/**
 * When a test fails and its tear-down fails too, JUnit throws both together, and the report of
 * the instrumentation may show the tear-down's failure in place of the test's own (big run
 * 51793924493: "waiting until the lock screen is gone" hid the failed alarm screen). This rule,
 * outermost, throws the test's own failure with the later ones attached as suppressed, so the
 * report names what the test found. It changes nothing when only one of them fails.
 */
class FirstFailureFirst : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            try {
                base.evaluate()
            } catch (e: MultipleFailureException) {
                val first = e.failures.first()
                e.failures.drop(1).forEach { if (it !== first) first.addSuppressed(it) }
                throw first
            }
        }
    }
}
