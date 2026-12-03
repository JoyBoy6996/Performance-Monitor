package com.framescope.monitor.daemon

import java.security.SecureRandom

/**
 * The one-line bootstrap sent through the phone's own ADB-over-TLS shell.
 *
 * The child ignores SIGHUP and starts a new session when setsid is available.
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

    fun command(port: Int, token: String, packageName: String = "com.qstats.fpsmonitor", apkPath: String? = null): String {
        require(port in 1024..65535) { "Invalid daemon port: $port" }
        require(isToken(token)) { "The daemon token must be 256 bits of hex" }
        require(packageName.matches(Regex("""[A-Za-z0-9_.]+"""))) { "Invalid package name" }

        val apk = apkPath?.let { path ->
            require(path.startsWith("/") && !path.contains('\n')) { "Invalid APK path" }
            "'" + path.replace("'", "'\"'\"'") + "'"
        }
        return buildString {
            if (apk != null) append("APK=$apk; ")
            else append("APK=$(pm path $packageName | head -n 1 | cut -d: -f2); ")
            append("test -r \"\$APK\" || { echo 'Installed APK is not readable' >&2; exit 1; }; ")
            append("LOG=${logPath(port)}; ")
            append("umask 077; : >\"\$LOG\" || { echo 'Cannot create daemon log in /data/local/tmp' >&2; exit 1; }; ")
            append("export CLASSPATH=\"\$APK\"; ")
            append("if command -v setsid >/dev/null 2>&1; then DETACH=setsid; else DETACH=; fi; ")
            append("(trap '' HUP; exec \$DETACH /system/bin/app_process /system/bin ")
            append("com.qstats.fpsmonitor.daemon.QstatsDaemonMain --port $port --token $token --startup-lease")
            append(") >\"\$LOG\" 2>&1 </dev/null & ")
            append("PID=\$!; sleep 1; ")
            append("if kill -0 \$PID 2>/dev/null; then echo $LAUNCHED; ")
            append("else cat \"\$LOG\" >&2; echo 'Daemon exited during startup' >&2; exit 1; fi")
        }
    }
}
