package com.weiboreopen.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

internal enum class LauncherIcon(
    val label: String,
    val drawable: Int,
    val previewDrawable: Int,
    private val alias: String,
) {
    Default("经典", R.mipmap.ic_launcher_default, R.drawable.vebo_preview, "DefaultLauncher"),
    Alternate("暗夜", R.mipmap.ic_launcher_alternate, R.drawable.vebo_preview_night, "AlternateLauncher"),
    ;

    private fun component(context: Context) = ComponentName(context.packageName, "${context.packageName}.$alias")

    fun select(context: Context) {
        context.packageManager.setComponentEnabledSettings(
            entries.map { icon ->
                PackageManager.ComponentEnabledSetting(
                    icon.component(context),
                    if (icon == this) {
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    } else {
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    },
                    PackageManager.DONT_KILL_APP,
                )
            },
        )
    }

    companion object {
        fun current(context: Context): LauncherIcon =
            if (context.packageManager.getComponentEnabledSetting(Alternate.component(context)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            ) {
                Alternate
            } else {
                Default
            }
    }
}
