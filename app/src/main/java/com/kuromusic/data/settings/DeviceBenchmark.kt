package com.kuromusic.data.settings

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.kuromusic.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/** Picks a [PerformanceMode] for this phone. The measurements are not shown anywhere. */
object DeviceBenchmark {

    suspend fun recommend(context: Context): PerformanceMode = withContext(Dispatchers.Default) {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also { manager?.getMemoryInfo(it) }
        val gib = memory.totalMem / 1_073_741_824.0
        val cores = Runtime.getRuntime().availableProcessors()
        // A debug build runs unoptimised, so its timing says nothing about the phone.
        val slowCpu = !BuildConfig.DEBUG && timeWorkMs() > SLOW_CPU_MS
        val topClass = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            Build.VERSION.MEDIA_PERFORMANCE_CLASS >= Build.VERSION_CODES.S

        when {
            manager?.isLowRamDevice == true || gib < 3.0 || cores <= 4 || slowCpu -> PerformanceMode.PERFORMANCE
            topClass || gib > 6.5 -> PerformanceMode.QUALITY
            else -> PerformanceMode.BALANCED
        }
    }

    /** The best of three runs, so a busy moment doesn't count against the phone. */
    private fun timeWorkMs(): Long = (1..3).minOf {
        val start = System.nanoTime()
        var total = 0.0
        for (i in 1..WORK_STEPS) total += sqrt(i.toDouble())
        // Using the result keeps the loop from being optimised away.
        val elapsed = (System.nanoTime() - start) / 1_000_000
        if (total < 0) Long.MAX_VALUE else elapsed
    }

    private const val WORK_STEPS = 12_000_000
    private const val SLOW_CPU_MS = 220L
}
