package com.framescope.monitor.daemon

import com.framescope.monitor.adb.launchVerifiedDaemon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DaemonLifecycleTest {
    @Test fun retryOnlyReportedBindConflictsAndVerifyBeforeReturning() = runTest {
        var allocated = 4000
        val retired = mutableListOf<Int>()
        val verified = mutableListOf<Int>()
        val candidate = launchVerifiedDaemon({ ++allocated }, { "token-$allocated" },
            launch = { port, _ ->
                if (port == 4001) DaemonLaunch.PORT_CONFLICT else DaemonLaunch.LAUNCHED
            },
            readLog = { "" }, verify = { port, _ -> verified += port },
            retire = { port, _ -> retired += port })
        assertEquals(4002 to "token-4002", candidate)
        assertEquals(listOf(4002), verified)
        assertEquals(emptyList<Int>(), retired)
    }

    @Test fun retryBudgetAndFailedVerificationKeepEstablishedHelperUntouched() = runTest {
        var allocated = 4000
        val retired = mutableListOf<Int>()
        val conflict = runCatching {
            launchVerifiedDaemon({ ++allocated }, { "token-$allocated" },
                { _, _ -> DaemonLaunch.PORT_CONFLICT }, { "" },
                { _, _ -> error("Must not verify an occupied port") }, { port, _ -> retired += port })
        }
        assertEquals(4003, allocated)
        assertTrue(conflict.isFailure)
        assertTrue(retired.isEmpty())
        val failure = runCatching {
            launchVerifiedDaemon({ ++allocated }, { "token-$allocated" },
                { _, _ -> DaemonLaunch.LAUNCHED }, { "Unknown startup failure" },
                { _, _ -> error("Health request failed") }, { port, _ -> retired += port })
        }
        assertTrue(failure.isFailure)
        assertEquals(4004, allocated)
        assertEquals(listOf(4004), retired)
    }

    @Test fun cancellationCleansUpTheCandidateOnly() = runTest {
        val retired = mutableListOf<Int>()
        val failure = runCatching {
            launchVerifiedDaemon({ 4000 }, { "token" }, { _, _ -> DaemonLaunch.LAUNCHED }, { "" },
                { _, _ -> throw CancellationException() }, { port, _ -> retired += port })
        }
        assertTrue(failure.exceptionOrNull() is CancellationException)
        assertEquals(listOf(4000), retired)
    }

    @Test fun onlyUnavailableHardwareProbesBackOff() {
        val probe = UnavailableProbe()
        var attempts = 0
        fun read(at: Long, value: Int?) = probe.read(at) { attempts++; value }
        assertNull(read(0, null))
        assertNull(read(9_999, 60))
        assertEquals(1, attempts)
        assertEquals(60, read(10_000, 60))
        assertEquals(61, read(10_001, 61))
        assertEquals(3, attempts)
    }
}
