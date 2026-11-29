package com.framescope.monitor.ui.screens

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The eleven cards of a run.
 *
 * The screen and the PDF show the same run in the same order. The old details
 * screen showed a second and different summary above these cards - "Average
 * frame rate", a charts/table switch, a "what happened" timeline - which said
 * the same thing twice and pushed the cards below the fold. This test guards
 * the order of the cards and the absence of that block.
 */
class SceneCardLayoutTest {

    private fun source(name: String): String {
        val file = File("src/main/java/com/framescope/monitor/ui/screens/$name")
        assertTrue("${file.absolutePath} was not found", file.exists())
        return file.readText()
    }

    /** The cards that carry a title, in the order they are drawn. */
    private val cardTitles = listOf(
        "FPS & Temperature (°C)",
        "Frame Time (ms)",
        "CPU Usage (%)",
        "CPU Frequency (MHz)",
        "Power (W) & Capacity (%)",
        "CPU Temperature (°C)",
        "Device Detail"
    )

    @Test
    fun `the scene cards carry every chart in the order of the report`() {
        val text = source("SceneSessionCards.kt")
        var at = 0
        cardTitles.forEach { title ->
            val next = text.indexOf(title, at)
            assertTrue("$title is missing from the scene cards", next >= 0)
            at = next + title.length
        }
    }

    @Test
    fun `the details screen shows only the scene cards`() {
        val text = source("SessionDetailScreen.kt")
        listOf(
            "Average frame rate",
            "Lowest seconds",
            "Charts | Table",
            "What happened",
            "SessionSummaryCard",
            "SessionTimelinePanel"
        ).forEach { legacy ->
            assertFalse(
                "the legacy block '$legacy' is still on the details screen",
                text.contains(legacy)
            )
        }
        assertTrue("FPS and temperature are not on the details screen",
            text.contains("SceneFpsTemperatureOnly("))
        assertFalse("the other cards are still on the details screen",
            text.contains("SceneSessionCards("))
    }

    @Test
    fun `the details page draws only the frame rate and temperature card`() {
        val text = source("SceneSessionCards.kt")
        val start = text.indexOf("fun SceneFpsTemperatureOnly")
        assertTrue("the minimal details card is missing", start >= 0)
        val card = text.substring(start)
        assertTrue("the frame rate is missing", card.contains("\"FPS\" to Scene.fps"))
        assertTrue("the temperature is missing", card.contains("\"TEMP (°C)\" to Scene.temp"))
        listOf(
            "Frame Time (ms)", "CPU Usage (%)", "CPU Frequency (MHz)",
            "Power (W)", "CPU Temperature (°C)", "Device Detail", "Add a session note"
        ).forEach { other ->
            assertFalse("'$other' is still shown on the details page", card.contains(other))
        }
    }

    @Test
    fun `the report carries the same cards in the same order`() {
        val text = source("SessionShare.kt")
        var at = 0
        cardTitles.forEach { title ->
            val next = text.indexOf("\"$title\"", at)
            assertTrue("$title is missing from the report", next >= 0)
            at = next + title.length
        }
    }

    @Test
    fun `the frame rate chart keeps only frame rate and temperature`() {
        val text = source("SceneSessionCards.kt")
        val start = text.indexOf("Text(\"FPS & Temperature (°C)\"")
        assertTrue("the frame rate chart is missing", start >= 0)
        val end = text.indexOf("// Card 6", start)
        assertTrue("the frame rate chart has no end", end > start)
        val chart = text.substring(start, end)
        assertFalse("CPU load is still on the frame rate chart", chart.contains("CPU(%)"))
        assertFalse("GPU load is still on the frame rate chart", chart.contains("GPU(%)"))
        assertFalse("the CPU series is still drawn on the frame rate chart",
            chart.contains("session.cpuSeries"))
        assertFalse("the GPU series is still drawn on the frame rate chart",
            chart.contains("session.gpuPercentSeries"))
        assertTrue("the frame rate line is missing", chart.contains("\"FPS\" to Scene.fps"))
        assertTrue("the temperature line is missing", chart.contains("\"TEMP (°C)\" to Scene.temp"))
    }

    @Test
    fun `the report prints the name of the app with its version`() {
        val text = source("SessionShare.kt")
        assertTrue("the report does not name the version of the app",
            text.contains("appVersion(context, session.appPackage)"))
    }
}
