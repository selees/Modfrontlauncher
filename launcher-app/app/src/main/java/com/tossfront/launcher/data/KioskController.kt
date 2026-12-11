package com.tossfront.launcher.data

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import com.tossfront.launcher.KioskAdminReceiver

object KioskController {
    private fun dpm(context: Context): DevicePolicyManager? =
        context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager

    fun isDeviceOwner(context: Context): Boolean =
        runCatching { dpm(context)?.isDeviceOwnerApp(context.packageName) == true }.getOrDefault(false)

    fun isInLockTask(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
    }

    fun engageKiosk(activity: Activity) {
        val mgr = dpm(activity) ?: return
        if (!mgr.isDeviceOwnerApp(activity.packageName)) return
        val admin = KioskAdminReceiver.componentName(activity)
        runCatching {
            mgr.setLockTaskPackages(admin, arrayOf(activity.packageName))
            mgr.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            mgr.setStatusBarDisabled(admin, true)
            if (!isInLockTask(activity)) {
                activity.startLockTask()
            }
        }
    }

    fun releaseKiosk(activity: Activity) {
        val mgr = dpm(activity) ?: return
        if (!mgr.isDeviceOwnerApp(activity.packageName)) return
        val admin = KioskAdminReceiver.componentName(activity)
        runCatching {
            if (isInLockTask(activity)) {
                activity.stopLockTask()
            }
        }
        runCatching {
            mgr.setStatusBarDisabled(admin, false)
        }
    }

    @Suppress("DEPRECATION")
    fun clearDeviceOwner(activity: Activity): Boolean {
        val mgr = dpm(activity) ?: return false
        if (!mgr.isDeviceOwnerApp(activity.packageName)) return false
        releaseKiosk(activity)
        return runCatching {
            mgr.clearDeviceOwnerApp(activity.packageName)
            true
        }.getOrDefault(false)
    }
}
