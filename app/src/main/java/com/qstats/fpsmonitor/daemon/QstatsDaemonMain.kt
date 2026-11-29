package com.qstats.fpsmonitor.daemon

/**
 * The app_process entry point named by the on-device bootstrap command.
 *
 * The app keeps its `com.framescope.monitor` namespace; this thin alias only
 * makes the documented `com.qstats.fpsmonitor.daemon.QstatsDaemonMain` class
 * name resolvable from the installed APK.
 */
object QstatsDaemonMain {
    @JvmStatic
    fun main(args: Array<String>) = com.framescope.monitor.daemon.QstatsDaemonMain.main(args)
}
