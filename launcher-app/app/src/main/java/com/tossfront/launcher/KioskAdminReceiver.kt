package com.tossfront.launcher

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context

class KioskAdminReceiver : DeviceAdminReceiver() {
    companion object {
        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, KioskAdminReceiver::class.java)
    }
}
