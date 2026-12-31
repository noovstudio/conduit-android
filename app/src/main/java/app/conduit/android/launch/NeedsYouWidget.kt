package app.conduit.android.launch

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import app.conduit.android.MainActivity
import app.conduit.android.R
import app.conduit.android.data.NeedsYouItem
import app.conduit.android.data.NeedsYouKind
import app.conduit.android.data.tr
import java.util.Date

/**
 * How many approvals, questions and workstreams wait on the user (iOS `NeedsYouWidget`). It holds counts only, never
 * a chat's name or words, and a tap opens the Needs you list.
 *
 * ponytail: the dashboard in use only, as the background sweep reads no other; add the combined ones when one is.
 */
class NeedsYouWidget : AppWidgetProvider() {
    /** Placed, restarted, or the half-hourly redraw that takes an old count away. */
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) = draw(context)

    data class Counts(val approvals: Int, val questions: Int, val workstreams: Int, val checkedAtMs: Long) {
        val total: Int get() = approvals + questions + workstreams
        fun isFresh(nowMs: Long): Boolean = nowMs - checkedAtMs in 0 until LIFETIME_MS
    }

    companion object {
        const val OPEN_LINK = "conduit://widget/needs-you"

        /** iOS `NeedsYouWidgetSnapshot.lifetime`. */
        const val LIFETIME_MS = 15 * 60_000L

        private var counts: Counts? = null

        fun countsOf(items: List<NeedsYouItem>, checkedAtMs: Long) = Counts(
            approvals = items.count { it.kind == NeedsYouKind.APPROVAL },
            questions = items.count { it.kind == NeedsYouKind.QUESTION },
            workstreams = items.count { it.kind == NeedsYouKind.WORKSTREAM },
            checkedAtMs = checkedAtMs,
        )

        /** Every profile's waits were just read. */
        fun publish(context: Context, items: List<NeedsYouItem>, nowMs: Long = System.currentTimeMillis()) {
            synchronized(this) { counts = countsOf(items, nowMs) }
            draw(context)
        }

        /** A wait came or went since the last whole read; before one, a count would be of some profiles only. */
        fun recount(context: Context, items: List<NeedsYouItem>) {
            synchronized(this) { counts = countsOf(items, counts?.checkedAtMs ?: return) }
            draw(context)
        }

        /** Signed out, or on another dashboard. */
        fun clear(context: Context) {
            synchronized(this) { counts = null }
            draw(context)
        }

        fun isPlaced(context: Context): Boolean = ids(context).isNotEmpty()

        fun views(context: Context, nowMs: Long = System.currentTimeMillis()): RemoteViews {
            val shown = synchronized(this) { counts }?.takeIf { it.isFresh(nowMs) }
            val views = RemoteViews(context.packageName, R.layout.widget_needs_you)
            views.setTextViewText(R.id.needs_you_title, tr("Needs you"))
            views.setViewVisibility(R.id.needs_you_count, if (shown == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.needs_you_count, shown?.total?.toString().orEmpty())
            val kinds = shown?.let {
                listOf(tr("Approvals") to it.approvals, tr("Questions") to it.questions, tr("Workstreams") to it.workstreams)
                    .filter { (_, count) -> count > 0 }
                    .joinToString(" · ") { (kind, count) -> "$kind $count" }
            } ?: tr("Open Conduit to refresh")
            views.setTextViewText(R.id.needs_you_kinds, kinds)
            views.setViewVisibility(R.id.needs_you_kinds, if (kinds.isEmpty()) View.GONE else View.VISIBLE)
            views.setTextViewText(
                R.id.needs_you_time,
                shown?.let { DateFormat.getTimeFormat(context).format(Date(it.checkedAtMs)) }.orEmpty(),
            )
            val open = Intent(Intent.ACTION_VIEW, Uri.parse(OPEN_LINK), context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            views.setOnClickPendingIntent(
                R.id.needs_you_root,
                PendingIntent.getActivity(context, 4, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
            return views
        }

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, NeedsYouWidget::class.java)) ?: IntArray(0)

        private fun draw(context: Context) {
            val ids = ids(context)
            if (ids.isNotEmpty()) AppWidgetManager.getInstance(context).updateAppWidget(ids, views(context))
        }
    }
}
