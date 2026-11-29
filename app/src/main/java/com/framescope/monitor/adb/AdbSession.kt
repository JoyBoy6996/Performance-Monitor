package com.framescope.monitor.adb

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit

/**
 * One ADB-over-TLS connection to the phone's own adbd.
 *
 * A new instance is used for each setup step so the stored key is never
 * destroyed by `close()`: the key must survive for the next reboot.
 */
internal class AdbSession(context: Context) : AbsAdbConnectionManager() {
    private val identity = AdbIdentity(context)

    init {
        setApi(Build.VERSION.SDK_INT)
        setHostAddress(LOOPBACK)
        setTimeout(15, TimeUnit.SECONDS)
    }

    override fun getPrivateKey(): PrivateKey = identity.privateKey()

    override fun getCertificate(): Certificate = identity.certificate()

    override fun getDeviceName(): String = "Qstats"

    /** Runs one shell line as uid=2000 and returns exactly what it printed. */
    fun shell(command: String): String {
        val stream = openStream("shell:$command")
        return stream.use { it.openInputStream().bufferedReader().readText() }
    }

    internal companion object {
        const val LOOPBACK = "127.0.0.1"
    }
}
