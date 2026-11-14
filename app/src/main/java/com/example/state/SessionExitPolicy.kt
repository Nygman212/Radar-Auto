package com.example.state

/**
 * Pure lifecycle policy evaluating when RadarHUD should disconnect BLE/Navigation/Service
 * and exit after a trip completes and Android Auto disconnects.
 */
object SessionExitPolicy {

    /**
     * Returns true when a car session has disconnected (either right on disconnect
     * or once the trip ends while Android Auto is already disconnected) and there
     * is no active uncompleted trip requiring the telemetry service to stay alive.
     */
    fun shouldDisconnectAndExit(
        carWasConnectedInSession: Boolean,
        carSessionCurrentlyActive: Boolean,
        tripCompleted: Boolean,
        hasActiveDestination: Boolean
    ): Boolean {
        if (!carWasConnectedInSession) return false
        if (carSessionCurrentlyActive) return false
        return tripCompleted || !hasActiveDestination
    }
}
