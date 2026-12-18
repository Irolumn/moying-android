package com.moying.app

import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import java.util.Locale
import kotlin.math.ceil

/** Move real pointers across production cards. The list must move before ACTION_UP, independent of fling. */
internal object ScrollFrameRegression {
    fun run(instrumentation: Instrumentation, args: Bundle): Bundle {
        fun <T> main(block: () -> T): T {
            var result: Result<T>? = null
            instrumentation.runOnMainSync { result = runCatching(block) }
            return checkNotNull(result).getOrThrow()
        }
        fun await(label: String, ready: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 8000
            while (!main(ready)) {
                check(SystemClock.uptimeMillis() < deadline) { "Timed out waiting for $label" }
                Thread.sleep(50)
            }
        }
        val intent = Intent(instrumentation.targetContext, DebugScrollActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val host = instrumentation.startActivitySync(intent) as DebugScrollActivity
        val worker = HandlerThread("Scroll frame metrics").apply { start() }
        val results = Bundle()
        val density = host.resources.displayMetrics.density
        val minFps = args.getString("minFps")?.toDoubleOrNull() ?: 24.0
        val maxP95 = args.getString("maxP95Ms")?.toDoubleOrNull() ?: 150.0
        val frames = mutableListOf<Pair<Long, Long>>()
        var droppedReports = 0
        @Suppress("DEPRECATION")
        val period = main { (1_000_000_000L / host.windowManager.defaultDisplay.refreshRate).toLong() }
        val listener = Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
            val duration = frame.getMetric(FrameMetrics.TOTAL_DURATION)
            val deadline = if (Build.VERSION.SDK_INT >= 31) frame.getMetric(FrameMetrics.DEADLINE) else period
            if (duration > 0) synchronized(frames) {
                frames.add(duration to (if (deadline > 0) deadline else period))
                droppedReports += dropped
            }
        }
        fun pointer(start: Long, action: Int, x: Float, y: Float) = main {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { host.window.decorView.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        fun ready(page: Int) {
            await("grid $page") {
                host.hasWindowFocus() && host.activePage == page && !host.nav.isEmpty &&
                    (host.grid?.layoutInfo?.totalItemsCount ?: 0) >= 30 && host.grid?.isScrollInProgress == false
            }
            Thread.sleep(420)
        }
        fun navigate(page: Int) {
            val nav = main { host.nav }
            val x = nav.left + nav.width * (if (page == Theme.PagerMotion.HistoryPage) .74f else .26f)
            val y = nav.top + 31f * density
            val start = SystemClock.uptimeMillis()
            pointer(start, MotionEvent.ACTION_DOWN, x, y)
            Thread.sleep(65)
            pointer(start, MotionEvent.ACTION_UP, x, y)
            ready(page)
        }
        fun drag(label: String, distanceDp: Float = 84f, durationMs: Long = 1100) {
            val distance = distanceDp * density
            val x = main { host.window.decorView.width * .49f }
            val y = main { host.nav.top * .78f }
            fun offsets() = main {
                checkNotNull(host.grid).layoutInfo.visibleItemsInfo.associate { it.key to it.offset.y }
            }
            val initial = offsets()
            main { host.window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper)) }
            val start = SystemClock.uptimeMillis()
            pointer(start, MotionEvent.ACTION_DOWN, x, y)
            var position = y
            var midTravel = 0
            var sampledMidpoint = false
            fun travel(): Int = offsets().mapNotNull { (key, value) -> initial[key]?.minus(value) }
                .sorted().let { it.getOrNull(it.size / 2) ?: 0 }
            val endTravel: Int
            val elapsed: Long
            try {
                while (true) {
                    val elapsedMs = SystemClock.uptimeMillis() - start
                    val fraction = (elapsedMs.toFloat() / durationMs).coerceAtMost(1f)
                    position = y - fraction * distance
                    pointer(start, MotionEvent.ACTION_MOVE, x, position)
                    if (fraction >= .55f && !sampledMidpoint) {
                        sampledMidpoint = true
                        midTravel = travel()
                    }
                    if (fraction >= 1f) break
                    Thread.sleep(12)
                }
                endTravel = travel()
                elapsed = SystemClock.uptimeMillis() - start
            } finally {
                main { host.window.removeOnFrameMetricsAvailableListener(listener) }
                pointer(start, MotionEvent.ACTION_UP, x, position)
            }
            val (samples, lost) = synchronized(frames) {
                (frames.toList() to droppedReports).also { frames.clear(); droppedReports = 0 }
            }
            val times = samples.map { it.first }.sorted()
            val fps = 1000.0 * times.size / elapsed.coerceAtLeast(1)
            val p95 = (times.getOrNull(ceil(times.size * .95).toInt() - 1) ?: Long.MAX_VALUE) / 1e6
            val report = String.format(Locale.ROOT,
                "drag=%.0f/%.0fpx mid=%d frames=%d fps=%.1f p95=%.1fms overBudget=%d reportsLost=%d",
                endTravel.toFloat(), distance, midTravel, times.size, fps, p95, samples.count { it.first > it.second }, lost)
            results.putString(label, report)
            instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$label $report\n") })
            check(midTravel > distance * .15f && endTravel > distance * .55f) { "$label stuck during drag: $report" }
            check(fps >= minFps && p95 <= maxP95) { "$label below frame budget: $report" }
            await("scroll settle") { host.grid?.isScrollInProgress == false }
        }
        try {
            ready(0)
            drag("homeSlow")
            navigate(Theme.PagerMotion.HistoryPage)
            drag("historySlow")
            navigate(Theme.PagerMotion.HomePage)
            drag("homeAfterTab")
            main { host.styleChanged = true }
            ready(0)
            drag("homeAfterGlass")
            val cover = instrumentation.startActivitySync(Intent(instrumentation.targetContext,
                DebugPlaybackActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                await("home hidden") { !host.hasWindowFocus() && !host.window.decorView.isShown }
            } finally {
                main { cover.finish() }
            }
            ready(0)
            drag("homeAfterResume")
            drag("homeFast", 184f, 380)
            results.putString("scrollRegression", "passed")
            return results
        } finally {
            main { host.finish() }
            worker.quitSafely()
            worker.join(1500)
        }
    }
}
