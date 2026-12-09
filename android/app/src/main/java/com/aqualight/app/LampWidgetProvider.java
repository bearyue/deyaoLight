package com.aqualight.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

public final class LampWidgetProvider extends AppWidgetProvider {
    private static final String EXTRA_POWER = "com.aqualight.app.widget.POWER";

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] widgetIds) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.lamp_widget);
        Intent open = new Intent(Intent.ACTION_MAIN).setClass(context, MainActivity.class);
        views.setOnClickPendingIntent(R.id.widget_panel, activityIntent(context, 0, open));
        views.setOnClickPendingIntent(R.id.widget_on, powerIntent(context, 1, true));
        views.setOnClickPendingIntent(R.id.widget_off, powerIntent(context, 2, false));
        manager.updateAppWidget(widgetIds, views);
    }

    static Boolean requestedPower(Context context, Intent intent) {
        // Only the widget's immutable PendingIntents can use the non-exported alias.
        if (intent == null || !powerComponent(context).equals(intent.getComponent())
                || !intent.hasExtra(EXTRA_POWER)) return null;
        return intent.getBooleanExtra(EXTRA_POWER, false);
    }

    private static PendingIntent powerIntent(Context context, int requestCode, boolean on) {
        Intent intent = new Intent().setComponent(powerComponent(context)).putExtra(EXTRA_POWER, on);
        return activityIntent(context, requestCode, intent);
    }

    private static ComponentName powerComponent(Context context) {
        return new ComponentName(context, context.getPackageName() + ".WidgetPower");
    }

    private static PendingIntent activityIntent(Context context, int requestCode, Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
