package cn.limpu.hita.data.repository

import android.content.Context
import cn.limpu.hita.BuildConfig
import java.util.UUID

/** 每次同意签发新标识，退出再加入也不能续接上一次的检查或安装。 */
internal object BetaSubscription {
    private const val FILE = "update_subscription"
    private const val KEY = "beta_consent"

    val supported get() = BuildConfig.APPLICATION_ID == HITA_ID && !BuildConfig.DEBUG

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun current(context: Context): String? =
        if (supported) prefs(context).getString(KEY, null) else null

    fun setEnabled(context: Context, enable: Boolean) {
        if (!supported || (current(context) != null) == enable) return
        prefs(context).edit().putString(KEY, if (enable) UUID.randomUUID().toString() else null).apply()
    }
}
