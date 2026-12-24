package com.nuvio.app.core.ui

import android.app.Activity
import android.os.Process
import java.lang.ref.WeakReference
import kotlin.system.exitProcess

internal object ExitActivityHolder {
    private var activity: WeakReference<Activity>? = null

    fun bind(target: Activity) {
        activity = WeakReference(target)
    }

    fun unbind(target: Activity) {
        if (activity?.get() === target) activity = null
    }

    fun current(): Activity? = activity?.get()
}

actual fun platformExitApp() {
    // Finishing through the normal path lets the system flush pending SharedPreferences writes.
    val activity = ExitActivityHolder.current()
    if (activity != null && !activity.isFinishing) {
        activity.finishAffinity()
        return
    }
    Process.killProcess(Process.myPid())
    exitProcess(0)
}
