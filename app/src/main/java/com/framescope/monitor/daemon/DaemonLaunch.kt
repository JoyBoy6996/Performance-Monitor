package com.framescope.monitor.daemon

import java.security.SecureRandom

/**
 * The packaged bootstrap sent through the phone's own ADB-over-TLS shell.
 *
 * The child ignores SIGHUP, uses nohup when available and starts a new session with setsid.
 * Android may still stop it because of device process restrictions.
 * The token is hex and the port is an integer, so neither can inject a shell
 * command.
 */
internal object DaemonLaunch {
    const val PORT_CONFLICT = "qstats-daemon-port-conflict"
    const val LAUNCHED = "qstats-daemon-launched"

    fun logPath(port: Int) = "/data/local/tmp/qstats_daemon_$port.log"

    private val TOKEN_RE = Regex("""[0-9a-fA-F]{64}""")

    /** A new 256-bit token for every launch; the app saves it with the port. */
    fun newToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return DaemonProtocol.hex(bytes)
    }

    fun isToken(token: String) = TOKEN_RE.matches(token)

    fun command(script: String, port: Int, token: String, packageName: String, apkPath: String?): String {
        require(port in 1024..65535) { "Invalid daemon port: $port" }
        require(isToken(token)) { "The daemon token must be 256 bits of hex" }
        require(packageName.matches(Regex("""[A-Za-z0-9_.]+"""))) { "Invalid package name" }
        require(apkPath == null || (apkPath.startsWith("/") && '\n' !in apkPath)) { "Invalid APK path" }
        val apkArgument = apkPath.orEmpty().replace("'", "'\"'\"'")
        // Pass the packaged script to the authorized shell without staging a writable copy.
        return "set -- $port $token $packageName '$apkArgument'\n$script"
    }
}
