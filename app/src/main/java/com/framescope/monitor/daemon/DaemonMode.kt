package com.framescope.monitor.daemon

/**
 * Which shell path is feeding the app.
 *
 * The daemon is an upgrade, never a requirement. When it is absent the app
 * keeps the fixed Basic path exactly as before.
 */
enum class ShellMode {
    BASIC,
    DAEMON
}

/** The label shown in the status badge, shell logs and session details. */
fun shellModeLabel(mode: ShellMode): String = when (mode) {
    ShellMode.BASIC -> "Mode: Basic"
    ShellMode.DAEMON -> "Mode: Shell Daemon (UID 2000)"
}

/** A daemon that is not connected is Basic mode, not an error state. */
fun shellModeFor(daemonConnected: Boolean): ShellMode =
    if (daemonConnected) ShellMode.DAEMON else ShellMode.BASIC
