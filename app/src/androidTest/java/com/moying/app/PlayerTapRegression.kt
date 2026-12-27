package com.moying.app

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercise the production gesture surface with a seekable timeline and real touch events. */
internal object PlayerTapRegression {
    fun run(instrumentation: Instrumentation): Bundle {
        val host = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, DebugGlassActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as DebugGlassActivity
        val view = host.window.decorView
        val events = mutableListOf<String>()
        lateinit var controller: PlayerController
        try {
            val ready = CountDownLatch(1)
            instrumentation.runOnMainSync {
                controller = object : PlayerController by AndroidPlayerController(host) {
                    override fun getDuration() = 120_000L
                    override fun getPosition() = 60_000L
                }
                host.setContent {
                    PlayerGestures(
                        controller = controller,
                        onTap = { events.add("controls") },
                        onDoubleTap = { events.add("toggle") },
                        onSeek = { events.add("seek") },
                        onActive = {},
                        onFeedback = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                    androidx.compose.runtime.LaunchedEffect(Unit) {
                        androidx.compose.runtime.withFrameNanos { }
                        ready.countDown()
                    }
                }
            }
            check(ready.await(10, TimeUnit.SECONDS)) { "Gesture surface did not appear" }
            instrumentation.waitForIdleSync()
            fun touch(start: Long, action: Int, x: Float) {
                instrumentation.runOnMainSync {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                        view.width * x, view.height * .45f, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                }
            }
            fun tap(x: Float) {
                val start = SystemClock.uptimeMillis()
                touch(start, MotionEvent.ACTION_DOWN, x)
                Thread.sleep(30)
                touch(start, MotionEvent.ACTION_UP, x)
            }
            fun expect(label: String, expected: String) {
                Thread.sleep(ViewConfiguration.getDoubleTapTimeout().toLong() + 100)
                var actual = emptyList<String>()
                instrumentation.runOnMainSync { actual = events.toList(); events.clear() }
                check(actual == listOf(expected)) { "$label expected $expected, got $actual" }
            }
            for (x in listOf(.15f, .50f, .85f)) {
                tap(x)
                Thread.sleep(95)
                tap(x)
                expect("double tap at $x", "toggle")
            }
            tap(.15f)
            expect("single tap", "controls")
            val start = SystemClock.uptimeMillis()
            touch(start, MotionEvent.ACTION_DOWN, .25f)
            for (x in listOf(.35f, .50f, .65f)) {
                Thread.sleep(32)
                touch(start, MotionEvent.ACTION_MOVE, x)
            }
            touch(start, MotionEvent.ACTION_UP, .65f)
            expect("horizontal swipe", "seek")
            return Bundle().apply { putString("player-taps", "left, center, right, single tap and swipe passed") }
        } finally {
            instrumentation.runOnMainSync { controller.release(); host.finish() }
        }
    }
}
