package com.framescope.monitor.daemon

import android.os.Process
import java.io.File
import java.util.concurrent.CountDownLatch

/**
 * Entry point launched directly from Qstats' own APK with `app_process`.
 *
 * It runs as UID 2000 (shell), so it can read the hardware nodes and SurfaceFlinger
 * counters that an ordinary app cannot. It never needs a native binary: every
 * class comes from the installed APK.
 */
object QstatsDaemonMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val port = valueOf(args, "--port")?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: 27_910
        val token = valueOf(args, "--token")?.takeIf { it.length >= 32 } ?: DaemonLaunch.newToken().also { generated ->
            runCatching { File("/data/local/tmp/qstats_daemon.token").writeText(generated) }
        }
        val stopped = CountDownLatch(1)
        val authenticated = CountDownLatch(1)
        val server = DaemonServer(port, token,
            onAuthenticated = { authenticated.countDown() },
            onStopRequested = { stopped.countDown() })
        Runtime.getRuntime().addShutdownHook(Thread { server.stop() })
        try {
            server.start()
        } catch (failure: java.net.BindException) {
            if (!failure.message.orEmpty().contains("in use", ignoreCase = true)) throw failure
            println(DaemonLaunch.PORT_CONFLICT)
            return
        }
        if ("--startup-lease" in args &&
            !authenticated.await(25, java.util.concurrent.TimeUnit.SECONDS)) {
            server.stop()
            return
        }
        println("Qstats daemon active: uid=${Process.myUid()} port=$port")
        // app_process keeps running until the process is killed or STOP arrives.
        // A latch blocks without joining the current thread to itself.
        stopped.await()
    }

    private fun valueOf(args: Array<String>, key: String): String? {
        val index = args.indexOf(key)
        return args.getOrNull(index + 1)
    }
}
