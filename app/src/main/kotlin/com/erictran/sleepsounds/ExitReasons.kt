package com.erictran.sleepsounds

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

/** Turns Android's record of why the app's process ended into a sentence for a cut-off night. */
object ExitReasons {
    /**
     * Explains the first time the app's process ended after [startedAt], which for a night that
     * was cut off is the death of the process that was recording it. Null when Android has no
     * record, or before Android 11.
     */
    fun explain(context: Context, startedAt: Long): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val exits = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 0)
        val exit = exits.filter { it.timestamp >= startedAt }.minByOrNull { it.timestamp } ?: return null
        if (Phone.isTcl && exit.reason == ApplicationExitInfo.REASON_USER_REQUESTED && exit.description.orEmpty().contains("(system)")) {
            return "at ${formatTimeOfDay(exit.timestamp)}, $CLOSED_BY_PHONE"
        }
        val detail = exit.description?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        return "at ${formatTimeOfDay(exit.timestamp)}, ${describe(exit)}$detail."
    }

    /** Rewords what versions before 0.8 stored when the phone closed the app. */
    fun readable(stored: String): String =
        if ("[FORCE STOP]" in stored && "(system)" in stored) stored.substringBefore(", ") + ", $CLOSED_BY_PHONE" else stored

    private const val CLOSED_BY_PHONE = "the phone closed the app, most likely because of its Sleep saving mode."

    @RequiresApi(Build.VERSION_CODES.R)
    private fun describe(exit: ApplicationExitInfo): String = when (exit.reason) {
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "Sleep Sounds crashed"
        ApplicationExitInfo.REASON_ANR -> "Sleep Sounds stopped responding"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone ran out of memory and closed it"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android closed it for using too much battery"
        ApplicationExitInfo.REASON_FREEZER -> "Android froze it"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "it was force-stopped"
        ApplicationExitInfo.REASON_USER_STOPPED -> "it was closed from settings or the task manager"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission was changed"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE ->
            "the app was updated or changed"
        ApplicationExitInfo.REASON_SIGNALED -> "the system ended it"
        ApplicationExitInfo.REASON_EXIT_SELF -> "it closed itself"
        else -> "the system ended it"
    }
}
