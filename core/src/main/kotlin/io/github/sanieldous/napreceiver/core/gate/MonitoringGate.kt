package io.github.sanieldous.napreceiver.core.gate

/**
 * M9: the single place that answers "may monitoring start?". Version 1 always says yes. A later
 * paid model in the `play` variant plugs in here without touching watchdog or service.
 *
 * A gate is only consulted before a start. It must never end monitoring that is already running.
 */
public fun interface MonitoringGate {
    public fun mayStartMonitoring(): GateDecision
}

public sealed interface GateDecision {
    public data object Allowed : GateDecision
    public data class Denied(val reasonCode: String) : GateDecision
}

public object AlwaysAllowedGate : MonitoringGate {
    override fun mayStartMonitoring(): GateDecision = GateDecision.Allowed
}
