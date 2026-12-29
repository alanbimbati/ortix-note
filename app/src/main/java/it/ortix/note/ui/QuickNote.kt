package it.ortix.note.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import com.omgodse.notally.R
import com.omgodse.notally.activities.MakeList
import com.omgodse.notally.activities.TakeNote

private fun Context.fresh(activity: Class<*>) = Intent(this, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

private fun Context.pending(activity: Class<*>) = PendingIntent.getActivity(this, 0, fresh(activity), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

/** Il tasto «Nota rapida» accanto a Wi-Fi e torcia. */
class QuickTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun(::open) else open()
    }

    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    private fun open() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startActivityAndCollapse(pending(TakeNote::class.java))
        else startActivityAndCollapse(fresh(TakeNote::class.java))
    }
}

/** Il widget con i due tasti: nota e lista. */
class QuickWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val view = RemoteViews(context.packageName, R.layout.widget_quick)
        view.setOnClickPendingIntent(R.id.TakeNote, context.pending(TakeNote::class.java))
        view.setOnClickPendingIntent(R.id.MakeList, context.pending(MakeList::class.java))
        ids.forEach { manager.updateAppWidget(it, view) }
    }
}
