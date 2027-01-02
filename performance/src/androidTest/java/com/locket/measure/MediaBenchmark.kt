package com.locket.measure

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(androidx.benchmark.macro.ExperimentalMacrobenchmarkApi::class)
@RunWith(AndroidJUnit4::class)
class MediaBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()
    private val target = "com.locket.app.profile"

    @Test fun coldStartup() = benchmark.measureRepeated(
        packageName = target,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Ignore(),
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = { pressHome() }
    ) { startActivityAndWait() }

    // Explicit opt-in on a test account with a populated feed. Never swipe the login UI.
    @Test fun feedFrames() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("feedReady") == "true")
        benchmark.measureRepeated(
            packageName = target,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Ignore(),
            iterations = 5,
            setupBlock = { check(device.currentPackageName == target) }
        ) {
            val x = device.displayWidth / 2
            val h = device.displayHeight
            repeat(4) {
                device.swipe(x, h * 7 / 10, x, h * 3 / 10, 20)
                Thread.sleep(550)
            }
        }
    }
}
