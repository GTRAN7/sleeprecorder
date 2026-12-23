package com.erictran.sleepsounds

import android.content.Context
import android.os.Build
import android.provider.Settings

/** What is special about the phone the app runs on. */
object Phone {
    val isTcl = Build.MANUFACTURER.orEmpty().equals("TCL", ignoreCase = true)

    /** Opens TCL's battery settings, where Sleep saving mode can be switched off. */
    const val ACTION_TCL_SLEEP_SETTINGS = "action.tct.sleep.settings"

    /** Whether TCL's Sleep saving mode, which closes apps at night, is on. It is unless switched off. */
    fun sleepSavingModeOn(context: Context): Boolean = isTcl && runCatching {
        Settings.Secure.getInt(context.contentResolver, "tct_sleep_save_mode_enable", 1) == 1
    }.getOrDefault(true)
}
