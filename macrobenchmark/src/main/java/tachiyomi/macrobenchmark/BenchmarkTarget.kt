package tachiyomi.macrobenchmark

import androidx.test.platform.app.InstrumentationRegistry

internal val benchmarkTargetPackage: String
    get() = checkNotNull(InstrumentationRegistry.getArguments().getString("benchmarkTargetPackage")) {
        "Missing benchmarkTargetPackage instrumentation argument"
    }
