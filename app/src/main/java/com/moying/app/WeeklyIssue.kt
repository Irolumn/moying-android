package com.moying.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters

internal fun issueMonday(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

internal fun issueNumber(day: LocalDate): String =
    day.get(IsoFields.WEEK_BASED_YEAR).toString() + " · 第 " +
        day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR).toString().padStart(2, '0') + " 期"

internal fun issueDates(monday: LocalDate): String {
    fun part(day: LocalDate) = day.monthValue.toString().padStart(2, '0') + "." + day.dayOfMonth.toString().padStart(2, '0')
    return part(monday) + " — " + part(monday.plusDays(6))
}

// Rotate only the eligible covers. Do not reshuffle the feed or surface dismissed titles.
internal fun <T> weeklyCovers(covers: List<T>, monday: LocalDate): List<T> {
    if (covers.size <= 1) return covers
    val week = Math.floorDiv(monday.toEpochDay() - 4L, 7L)
    val start = Math.floorMod(week, covers.size.toLong()).toInt()
    return covers.drop(start) + covers.take(start)
}

@Composable
internal fun rememberIssueMonday(): LocalDate = issueMonday(rememberIssueDate())

@Composable
internal fun rememberIssueDate(): LocalDate {
    val view = LocalView.current
    var today by remember { mutableStateOf(LocalDate.now()) }
    DisposableEffect(view) {
        val context = view.context.applicationContext
        val lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle
        fun refresh() { today = LocalDate.now() }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh() }
        val changes = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        lifecycle?.addObserver(observer)
        ContextCompat.registerReceiver(context, changes, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            lifecycle?.removeObserver(observer)
            context.unregisterReceiver(changes)
        }
    }
    return today
}
