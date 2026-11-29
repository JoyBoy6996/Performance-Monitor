package com.framescope.monitor.daemon

import java.security.SecureRandom

/**
 * The one-line bootstrap sent through the phone's own ADB-over-TLS shell.
 *
 * Everything after `nohup setsid` is detached from the ADB connection, so
 * turning Wireless Debugging or Wi-Fi off afterwards cannot stop the daemon.
 * The token is hex and the port is an integer, so neither can inject a shell
 * command.
 */
internal object DaemonLaunch {
    private val TOKEN_RE = Regex("""[0-9a-fA-F]{64}""")

    /** True for a token the daemon will accept. Used to reuse a saved token. */
    fun isToken(value: String): Boolean = TOKEN_RE.matches(value)

    /** A new 256-bit token for every launch; the app saves it with the port. */
    fun newToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun command(port: Int, token: String, packageName: String = "com.qstats.fpsmonitor"): String {
        require(port in 1024..65535) { "Invalid daemon port: $port" }
        require(TOKEN_RE.matches(token)) { "The daemon token must be 256 bits of hex" }
        require(packageName.matches(Regex("""[A-Za-z0-9_.]+"""))) { "Invalid package name" }

        return buildString {
            append("APK=$(pm path $packageName | head -n 1 | cut -d: -f2); ")
            append("nohup setsid sh -c ")
            append('"')
            append("CLASSPATH=\$APK /system/bin/app_process /system/bin ")
            append("com.qstats.fpsmonitor.daemon.QstatsDaemonMain ")
            append("--port $port --token $token")
            append('"')
            append(" >/data/local/tmp/qstats_daemon.log 2>&1 </dev/null & ")
            append("echo qstats-daemon-launched")
        }
    }
}
