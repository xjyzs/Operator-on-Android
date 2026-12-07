package com.xjyzs.operator.utils.execute

import com.xjyzs.operator.utils.execute.NetSpeed.sampleRxSpeed
import kotlinx.coroutines.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * 读取 CPU 频率，以获取应用是否加载完成
 */
object CPUFreq {
    private var scalingMaxFreq: Long = -1L
    private var maxCpuDir: String = ""
    private val executor get() = ShellExecutor.getInstance()

    suspend fun init() {
        try {
            initCpuFreq()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun initCpuFreq() {
        val dirList = executor.execute("ls /sys/devices/system/cpu/cpufreq/").stdout.split("\n")
            .filter { it.isNotBlank() }
        maxCpuDir =
            dirList.maxByOrNull { it } ?: throw RuntimeException("No cpufreq directories found")
        scalingMaxFreq =
            executor.execute("cat /sys/devices/system/cpu/cpufreq/$maxCpuDir/scaling_max_freq").stdout.trim()
                .toLong()
    }

    suspend fun getScalingCurFreq(): Long {
        try {
            if (maxCpuDir.isEmpty()) {
                initCpuFreq()
            }
            return executor.execute("cat /sys/devices/system/cpu/cpufreq/$maxCpuDir/scaling_cur_freq").stdout.trim()
                .toLong()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return -1L
        }
    }

    suspend fun isCpuIdle(): Boolean {
        val cur = getScalingCurFreq()
        val max = scalingMaxFreq
        return cur <= 0 || max <= 0 || cur.toFloat() / max < 0.55f  // 读不到就不参与判断
    }

    suspend fun waitForPageStable(
        timeout: Duration = 18.seconds,
        packageName: String,
        sampleIntervalMs: Long = 200L,
        thresholdBps: Double = 6000.0, // 6 KB/s
        stableCount: Int = 3,
    ) {
        val start = TimeSource.Monotonic.markNow()
        var cpuIdleCnt = 0
        var netIdleCnt = 0
        while (start.elapsedNow() < timeout) {
            val speed = sampleRxSpeed(packageName, sampleIntervalMs)
            if (speed < thresholdBps) netIdleCnt++
            else netIdleCnt = 0

            if (isCpuIdle()) cpuIdleCnt++
            else cpuIdleCnt = 0

            if (cpuIdleCnt >= stableCount && netIdleCnt >= stableCount) return
        }
    }
}
