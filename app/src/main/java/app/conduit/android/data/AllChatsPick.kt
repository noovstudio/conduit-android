package app.conduit.android.data

import android.content.Context

/**
 * Whether Chats shows All or one profile, kept on this phone for each
 * dashboard (iOS `AllProfilesChatsSettings.isOn`). Which profile is the saved
 * sign-in's own. Only a pick in Chats changes it: opening a chat, from the
 * list or a notification, never does.
 */
object AllChatsPick {
    private const val KEY = "conduit.v2.allProfilesChats"

    fun load(context: Context, dashboardId: String?): Boolean = dashboardId != null && dashboardId in saved(context)

    fun save(context: Context, dashboardId: String?, all: Boolean) {
        if (dashboardId == null) return
        val now = saved(context)
        prefs(context).edit().putStringSet(KEY, if (all) now + dashboardId else now - dashboardId).apply()
    }

    private fun saved(context: Context): Set<String> = prefs(context).getStringSet(KEY, null).orEmpty()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("conduit_device", Context.MODE_PRIVATE)
}
