package com.medram.aurelserver.model

/** Standardized lifecycle states for media services managed by Aurel Server. */
enum class ServiceState {
    NOT_INSTALLED,
    INSTALLING,
    INSTALLED,
    STARTING,
    PROCESS_READY,
    SOCKET_READY,
    API_READY,
    RUNNING,
    STOPPING,
    STOPPED,
    UNHEALTHY,
    RECOVERING,
    FAILED,
    ERROR,
    BLOCKED,
    DISABLED,
    CRASH_LOOP_PROTECTION,
    TEST_MODE,
    UPDATING;

    val isRunning: Boolean get() = this == RUNNING || this == API_READY

    val isReady: Boolean get() = this == API_READY || this == RUNNING

    val isStarting: Boolean get() = this == STARTING || this == PROCESS_READY || this == SOCKET_READY || this == RECOVERING

    val isTransitioning: Boolean
        get() = this == STARTING || this == PROCESS_READY || this == SOCKET_READY ||
            this == API_READY || this == STOPPING || this == INSTALLING || this == UPDATING ||
            this == RECOVERING

    val displayStatus: String
        get() = when (this) {
            RUNNING -> "Running"
            API_READY -> "API Ready"
            SOCKET_READY -> "Socket Ready"
            PROCESS_READY -> "Process Ready"
            STARTING -> "Starting"
            RECOVERING -> "Recovering"
            STOPPING -> "Stopping"
            STOPPED -> "Stopped"
            UNHEALTHY -> "Unhealthy"
            FAILED -> "Failed"
            ERROR -> "Error"
            BLOCKED -> "Blocked"
            DISABLED -> "Disabled"
            CRASH_LOOP_PROTECTION -> "Crash Loop Protection"
            TEST_MODE -> "Test Mode"
            INSTALLING -> "Installing"
            INSTALLED -> "Installed"
            UPDATING -> "Updating"
            NOT_INSTALLED -> "Not Installed"
        }

    val displayLabel: String get() = displayStatus

    val displayName: String get() = displayStatus
}
