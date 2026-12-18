package app.phraselock

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Allows PhraseLock to be registered as an optional Device Admin app. */
class PhraseLockAdminReceiver : DeviceAdminReceiver() {

    companion object {
        fun component(ctx: Context): ComponentName =
            ComponentName(ctx.applicationContext, PhraseLockAdminReceiver::class.java)

        fun isActive(ctx: Context): Boolean {
            val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return false
            return dpm.isAdminActive(component(ctx))
        }
    }

    override fun onEnabled(context: Context, intent: Intent) {
        Diag.log(context, "device admin enabled")
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        Diag.log(context, "device admin disable requested")
        return context.getString(R.string.device_admin_disable_warning)
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Diag.log(context, "device admin disabled")
    }
}
