package com.quicknotes.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Resizable Android Home Screen Widget for Arise Notes with customizable Liquid Glass
 * styling (style preset, glass opacity, accent glow tint, corner roundness, note filter,
 * max note count, and quick "+" composer button).
 */
public class AriseWidgetProvider extends AppWidgetProvider {

    public static final String EXTRA_OPEN_COMPOSER = "extra_open_composer";

    private static final int[] ROW_IDS = {
            R.id.widget_row_1, R.id.widget_row_2, R.id.widget_row_3, R.id.widget_row_4
    };
    private static final int[] TITLE_IDS = {
            R.id.widget_row_1_title, R.id.widget_row_2_title, R.id.widget_row_3_title, R.id.widget_row_4_title
    };
    private static final int[] BODY_IDS = {
            R.id.widget_row_1_body, R.id.widget_row_2_body, R.id.widget_row_3_body, R.id.widget_row_4_body
    };
    private static final int[] TIME_IDS = {
            R.id.widget_row_1_time, R.id.widget_row_2_time, R.id.widget_row_3_time, R.id.widget_row_4_time
    };

    private static final class WidgetNote {
        String id;
        String title;
        String body;
        long createdAt;
        long reminderAt; // 0 if no reminder
        int reminderCount;
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        if (context == null || appWidgetManager == null || appWidgetIds == null) return;
        for (int appWidgetId : appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, appWidgetId);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager, int appWidgetId, Bundle newOptions) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions);
        updateSingleWidget(context, appWidgetManager, appWidgetId);
    }

    public static void updateAllWidgets(Context context) {
        if (context == null) return;
        try {
            Context appCtx = context.getApplicationContext();
            AppWidgetManager manager = AppWidgetManager.getInstance(appCtx);
            if (manager == null) return;
            ComponentName cn = new ComponentName(appCtx, AriseWidgetProvider.class);
            int[] ids = manager.getAppWidgetIds(cn);
            if (ids != null && ids.length > 0) {
                for (int id : ids) {
                    updateSingleWidget(appCtx, manager, id);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void updateSingleWidget(Context ctx, AppWidgetManager manager, int widgetId) {
        try {
            // Load user widget customization options
            JSONObject cfg;
            try {
                cfg = new JSONObject(AlarmStore.loadWidgetConfigJson(ctx));
            } catch (Throwable ignored) {
                cfg = new JSONObject();
            }

            String style = cfg.optString("style", "liquid-dark");
            int opacityPct = Math.max(25, Math.min(98, cfg.optInt("opacity", 74)));
            String accent = cfg.optString("accent", "sapphire");
            int radiusDp = Math.max(12, Math.min(34, cfg.optInt("radius", 24)));
            String filter = cfg.optString("filter", "overdue-first");
            int maxNotes = Math.max(2, Math.min(4, cfg.optInt("maxNotes", 3)));
            boolean showTime = cfg.optBoolean("showTime", true);
            boolean showAddBtn = cfg.optBoolean("showAddBtn", true);

            boolean isLightStyle = "liquid-light".equals(style);

            // Measure current widget size so the Liquid Glass rounded corners are distortion-free
            int widthDp = 320;
            int heightDp = 180;
            try {
                Bundle opts = manager.getAppWidgetOptions(widgetId);
                if (opts != null) {
                    int mw = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                    int mh = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                    if (mw > 100) widthDp = mw;
                    if (mh > 70) heightDp = mh;
                }
            } catch (Throwable ignored) {}

            Bitmap bgBitmap = renderLiquidGlassBackdrop(widthDp, heightDp, style, opacityPct, accent, radiusDp);

            RemoteViews views = new RemoteViews(ctx.getPackageName(), R.layout.widget_arise_notes);
            views.setImageViewBitmap(R.id.widget_glass_bg, bgBitmap);

            // Adaptive text colors for dark glass vs crystal light glass
            int primaryText = isLightStyle ? Color.parseColor("#0F172A") : Color.parseColor("#F8FAFC");
            int secondaryText = isLightStyle ? Color.parseColor("#334155") : Color.parseColor("#CBD5E1");
            int accentText = isLightStyle ? Color.parseColor("#1D4ED8") : getAccentTextColor(accent);
            int overdueText = isLightStyle ? Color.parseColor("#9A3412") : Color.parseColor("#FDE68A");
            int rowBgRes = isLightStyle ? R.drawable.widget_row_glass_light : R.drawable.widget_row_glass_dark;

            views.setTextColor(R.id.widget_title, primaryText);
            views.setTextColor(R.id.widget_badge, accentText);
            views.setTextColor(R.id.widget_empty, secondaryText);
            views.setViewVisibility(R.id.widget_add_btn, showAddBtn ? View.VISIBLE : View.GONE);

            // Load and filter saved notes
            List<WidgetNote> allNotes = parseWidgetNotes(AlarmStore.loadWidgetNotesJson(ctx));
            long now = System.currentTimeMillis();
            int dueCount = 0;
            for (WidgetNote n : allNotes) {
                if (n.reminderAt > 0 && n.reminderAt <= now) {
                    dueCount++;
                }
            }

            List<WidgetNote> filtered = new ArrayList<>();
            for (WidgetNote n : allNotes) {
                if ("reminders".equals(filter) && n.reminderAt <= 0) continue;
                filtered.add(n);
            }

            if ("overdue-first".equals(filter)) {
                final long refNow = now;
                Collections.sort(filtered, (a, b) -> {
                    boolean aOver = a.reminderAt > 0 && a.reminderAt <= refNow;
                    boolean bOver = b.reminderAt > 0 && b.reminderAt <= refNow;
                    if (aOver != bOver) return aOver ? -1 : 1;
                    boolean aRem = a.reminderAt > 0;
                    boolean bRem = b.reminderAt > 0;
                    if (aRem != bRem) return aRem ? -1 : 1;
                    return Long.compare(b.createdAt, a.createdAt);
                });
            }

            String countLabel = allNotes.size() == 1 ? "1 note" : (allNotes.size() + " notes");
            if (dueCount > 0) {
                countLabel = dueCount + " due · " + countLabel;
                views.setTextColor(R.id.widget_badge, overdueText);
            }
            views.setTextViewText(R.id.widget_badge, countLabel);

            // Click on header opens the app
            views.setOnClickPendingIntent(R.id.widget_header, buildLaunchIntent(ctx, widgetId * 10 + 1, null, false));
            views.setOnClickPendingIntent(R.id.widget_empty, buildLaunchIntent(ctx, widgetId * 10 + 2, null, true));
            views.setOnClickPendingIntent(R.id.widget_add_btn, buildLaunchIntent(ctx, widgetId * 10 + 3, null, true));

            int visibleCount = Math.min(maxNotes, Math.min(ROW_IDS.length, filtered.size()));
            SimpleDateFormat shortFmt = new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault());

            for (int i = 0; i < ROW_IDS.length; i++) {
                if (i < visibleCount) {
                    WidgetNote note = filtered.get(i);
                    boolean isOverdue = note.reminderAt > 0 && note.reminderAt <= now;

                    views.setViewVisibility(ROW_IDS[i], View.VISIBLE);
                    views.setInt(ROW_IDS[i], "setBackgroundResource", isOverdue ? R.drawable.widget_row_overdue : rowBgRes);

                    String displayTitle = (note.title != null && !note.title.isEmpty())
                            ? note.title
                            : (note.body != null && !note.body.isEmpty() ? note.body : "Untitled Note");
                    String displayBody = (note.title != null && !note.title.isEmpty())
                            ? (note.body != null ? note.body : "")
                            : "";

                    views.setTextViewText(TITLE_IDS[i], displayTitle);
                    views.setTextColor(TITLE_IDS[i], primaryText);

                    if (!displayBody.isEmpty()) {
                        views.setViewVisibility(BODY_IDS[i], View.VISIBLE);
                        views.setTextViewText(BODY_IDS[i], displayBody.replace('\n', ' '));
                        views.setTextColor(BODY_IDS[i], secondaryText);
                    } else {
                        views.setViewVisibility(BODY_IDS[i], View.GONE);
                    }

                    if (showTime) {
                        views.setViewVisibility(TIME_IDS[i], View.VISIBLE);
                        if (note.reminderAt > 0) {
                            String prefix = isOverdue ? "Due · " : "⏰ ";
                            String extra = note.reminderCount > 1 ? (" (+" + (note.reminderCount - 1) + ")") : "";
                            views.setTextViewText(TIME_IDS[i], prefix + shortFmt.format(new Date(note.reminderAt)) + extra);
                            views.setTextColor(TIME_IDS[i], isOverdue ? overdueText : accentText);
                        } else if (note.createdAt > 0) {
                            views.setTextViewText(TIME_IDS[i], shortFmt.format(new Date(note.createdAt)));
                            views.setTextColor(TIME_IDS[i], secondaryText);
                        } else {
                            views.setViewVisibility(TIME_IDS[i], View.GONE);
                        }
                    } else {
                        views.setViewVisibility(TIME_IDS[i], View.GONE);
                    }

                    views.setOnClickPendingIntent(
                            ROW_IDS[i],
                            buildLaunchIntent(ctx, widgetId * 10 + 4 + i, note.id, false)
                    );
                } else {
                    views.setViewVisibility(ROW_IDS[i], View.GONE);
                }
            }

            if (visibleCount == 0) {
                views.setViewVisibility(R.id.widget_empty, View.VISIBLE);
                views.setTextViewText(
                        R.id.widget_empty,
                        "reminders".equals(filter)
                                ? "No reminders scheduled — tap + to add one"
                                : "No notes yet — tap + to capture one"
                );
            } else {
                views.setViewVisibility(R.id.widget_empty, View.GONE);
            }

            manager.updateAppWidget(widgetId, views);
        } catch (Throwable ignored) {}
    }

    private static PendingIntent buildLaunchIntent(Context ctx, int reqCode, String noteId, boolean openComposer) {
        Intent intent = new Intent(ctx, MainActivity.class);
        if (noteId != null && !noteId.isEmpty()) {
            intent.putExtra(AlarmScheduler.EXTRA_NOTE_ID, noteId);
        }
        if (openComposer) {
            intent.putExtra(EXTRA_OPEN_COMPOSER, true);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(ctx, reqCode, intent, flags);
    }

    private static List<WidgetNote> parseWidgetNotes(String rawJson) {
        List<WidgetNote> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(rawJson != null ? rawJson : "[]");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                WidgetNote n = new WidgetNote();
                n.id = o.optString("id", "");
                n.title = o.optString("title", "");
                n.body = o.optString("body", "");
                n.createdAt = o.optLong("createdAt", 0L);
                n.reminderAt = o.isNull("reminderAt") ? 0L : o.optLong("reminderAt", 0L);
                n.reminderCount = o.optInt("reminderCount", n.reminderAt > 0 ? 1 : 0);
                list.add(n);
            }
        } catch (Throwable ignored) {}
        return list;
    }

    private static int getAccentColor(String accent) {
        if ("cyan".equals(accent)) return Color.rgb(56, 189, 248);
        if ("violet".equals(accent)) return Color.rgb(139, 92, 246);
        if ("emerald".equals(accent)) return Color.rgb(16, 185, 129);
        if ("amber".equals(accent)) return Color.rgb(245, 158, 11);
        return Color.rgb(59, 130, 246); // sapphire
    }

    private static int getAccentTextColor(String accent) {
        if ("cyan".equals(accent)) return Color.parseColor("#BAE6FD");
        if ("violet".equals(accent)) return Color.parseColor("#DDD6FE");
        if ("emerald".equals(accent)) return Color.parseColor("#A7F3D0");
        if ("amber".equals(accent)) return Color.parseColor("#FDE68A");
        return Color.parseColor("#BFDBFE");
    }

    /**
     * Render a crisp, lightweight Liquid Glass card Bitmap matching the widget's aspect ratio
     * (under ~280 KB so RemoteViews IPC stays fast & well below Android's 1 MB Binder limit).
     */
    private static Bitmap renderLiquidGlassBackdrop(
            int widthDp,
            int heightDp,
            String style,
            int opacityPct,
            String accent,
            int radiusDp
    ) {
        float scale = 360f / Math.max(180, widthDp);
        int bw = Math.max(200, Math.min(380, Math.round(widthDp * scale)));
        int bh = Math.max(110, Math.min(380, Math.round(heightDp * scale)));
        float rad = Math.max(10f, Math.min(Math.min(bw, bh) * 0.42f, radiusDp * scale));

        Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF rect = new RectF(1.5f, 1.5f, bw - 1.5f, bh - 1.5f);

        int accentRgb = getAccentColor(accent);
        int ar = Color.red(accentRgb);
        int ag = Color.green(accentRgb);
        int ab = Color.blue(accentRgb);

        float alphaFactor = opacityPct / 100f;
        if ("pure-glass".equals(style)) {
            alphaFactor = Math.min(alphaFactor, 0.48f);
        } else if ("obsidian".equals(style)) {
            alphaFactor = Math.max(alphaFactor, 0.90f);
        }

        int baseAlpha = Math.max(48, Math.min(250, Math.round(alphaFactor * 255f)));

        int startColor;
        int endColor;
        int borderColor;
        int topHighlightColor;
        int sheenAlpha;

        if ("liquid-light".equals(style)) {
            startColor = Color.argb(baseAlpha, 244, 249, 255);
            endColor = Color.argb(baseAlpha, 224, 238, 252);
            borderColor = Color.argb(225, 255, 255, 255);
            topHighlightColor = Color.argb(240, 255, 255, 255);
            sheenAlpha = 115;
        } else if ("obsidian".equals(style)) {
            startColor = Color.argb(baseAlpha, 9, 20, 38);
            endColor = Color.argb(baseAlpha, 6, 13, 26);
            borderColor = Color.argb(95, ar, ag, ab);
            topHighlightColor = Color.argb(70, 255, 255, 255);
            sheenAlpha = 26;
        } else {
            // "liquid-dark" or "pure-glass"
            int topR = (int) (8 * 0.72f + ar * 0.28f);
            int topG = (int) (20 * 0.72f + ag * 0.28f);
            int topB = (int) (42 * 0.72f + ab * 0.28f);
            startColor = Color.argb(baseAlpha, topR, topG, topB);
            endColor = Color.argb(baseAlpha, 7, 17, 35);
            borderColor = Color.argb(128, 255, 255, 255);
            topHighlightColor = Color.argb(140, 255, 255, 255);
            sheenAlpha = "pure-glass".equals(style) ? 62 : 48;
        }

        // 1. Base frosted gradient fill
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, 0, bw * 0.85f, bh, startColor, endColor, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, rad, rad, paint);

        // 2. Diagonal Liquid Glass specular reflection sheen
        paint.setShader(new LinearGradient(
                0, 0, bw * 0.65f, bh * 0.65f,
                Color.argb(sheenAlpha, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP
        ));
        canvas.drawRoundRect(rect, rad, rad, paint);

        // 3. Soft accent refraction glow in top-left corner
        paint.setShader(new LinearGradient(
                0, 0, bw * 0.55f, bh * 0.45f,
                Color.argb("liquid-light".equals(style) ? 34 : 52, ar, ag, ab),
                Color.argb(0, ar, ag, ab),
                Shader.TileMode.CLAMP
        ));
        canvas.drawRoundRect(rect, rad, rad, paint);

        // 4. Crisp outer Liquid Glass specular rim
        paint.setShader(new LinearGradient(
                0, 0, 0, bh,
                topHighlightColor,
                Color.argb(Color.alpha(borderColor) / 2, Color.red(borderColor), Color.green(borderColor), Color.blue(borderColor)),
                Shader.TileMode.CLAMP
        ));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.0f);
        canvas.drawRoundRect(rect, rad, rad, paint);

        return bmp;
    }
}
