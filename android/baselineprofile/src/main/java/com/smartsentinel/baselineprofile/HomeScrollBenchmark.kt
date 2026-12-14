package com.smartsentinel.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Measures jank on the real phone: frame durations and overruns (frames later than the display's
 * deadline) while running the main journey, without and with the Baseline Profile.
 */
@RunWith(AndroidJUnit4::class)
class HomeScrollBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()

    @Test fun noProfile() = run(CompilationMode.None())

    @Test fun withProfile() = run(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun run(mode: CompilationMode) = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.WARM,
        iterations = 5,
        setupBlock = { startInDemo() },
    ) { mainJourney() }
}
