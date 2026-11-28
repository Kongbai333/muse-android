package com.muse.workspace.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;
import java.nio.charset.StandardCharsets;
import java.util.WeakHashMap;
import org.json.JSONObject;

/** Absolute document layout zoom, attached only to foreground account WebViews. */
final class WebPageZoom {
    private static final int[] LEVELS = {25, 33, 50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200, 250, 300};
    // Migrate the old chosen percentage, never a native scale or observed value.
    private static final String KEY = "page-zoom-percent";
    private final SharedPreferences display;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<WebView, State> pages = new WeakHashMap<>();
    private final Runnable changed;
    private final String script;
    private WebView active;

    private static final class State {
        int navigation, request;
        boolean ready, pending;
        double percent = Double.NaN;
        String message = "";
        Runnable timeout;
    }

    WebPageZoom(Context context, Runnable changed) {
        display = context.getSharedPreferences("muse-display", Context.MODE_PRIVATE);
        this.changed = changed;
        String loaded = "";
        try (var input = context.getAssets().open("page-zoom.js"); var bytes = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            loaded = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        } catch (java.io.IOException ignored) { }
        script = loaded;
    }

    int preferred() {
        int value = display.getInt(KEY, 100);
        return value >= 25 && value <= 300 ? value : 100;
    }

    void prepare(WebView web) {
        pages.put(web, new State());
        // One scale owner. An app upgrade restarts the process, discarding old native zoom.
        web.getSettings().setSupportZoom(false);
        web.getSettings().setBuiltInZoomControls(false);
        web.getSettings().setDisplayZoomControls(false);
    }

    void activate(WebView web) {
        if (active != web) suspend(active);
        active = web;
        refresh();
    }

    void deactivate() { suspend(active); active = null; }

    private void suspend(WebView web) {
        State state = pages.get(web);
        if (state == null) return;
        cancel(state); state.request++;
        // Parked pages keep their layout but do no observer work until activated again.
        try { web.evaluateJavascript("(()=>{const z=window.__musePageZoomV1;if(z)z.pause();})()", null); }
        catch (RuntimeException ignored) { }
    }

    void forget(WebView web) {
        suspend(web); pages.remove(web);
        if (active == web) active = null;
    }

    void navigation(WebView web) {
        State state = pages.get(web);
        if (state == null) return;
        cancel(state); state.navigation++; state.request++;
        state.ready = false; state.percent = Double.NaN; state.message = "";
        notifyActive(web);
    }

    void ready(WebView web) {
        State state = pages.get(web);
        if (state == null) return;
        state.ready = true;
        if (web == active) refresh();
    }

    void refresh() {
        WebView web = active;
        State state = pages.get(web);
        if (state == null || !state.ready) { notifyActive(web); return; }
        cancel(state);
        final int navigation = state.navigation, request = ++state.request, target = preferred();
        if (script.isEmpty()) { state.message = "缩放组件不可用"; state.percent = Double.NaN; notifyActive(web); return; }
        state.pending = true; state.message = "正在应用网页布局";
        state.timeout = () -> {
            if (!current(web, state, navigation, request)) return;
            state.pending = false; state.percent = Double.NaN;
            state.message = "未收到页面确认，可重试";
            notifyActive(web);
        };
        main.postDelayed(state.timeout, 1500);
        try {
            web.evaluateJavascript("(" + script + ")(" + target + ")", result -> {
                if (!current(web, state, navigation, request)) return;
                cancel(state);
                state.percent = Double.NaN; state.message = "页面不支持布局缩放，可重试";
                try {
                    JSONObject value = new JSONObject(result == null ? "{}" : result);
                    double actual = value.optDouble("percent", Double.NaN);
                    if (value.optBoolean("ok") && Double.isFinite(actual) && Math.abs(actual - target) < .6) {
                        state.percent = actual; state.message = "";
                    }
                } catch (org.json.JSONException ignored) { }
                notifyActive(web);
            });
        } catch (RuntimeException unavailable) {
            cancel(state); state.percent = Double.NaN; state.message = "页面缩放暂不可用，可重试";
        }
        notifyActive(web);
    }

    private boolean current(WebView web, State state, int navigation, int request) {
        return active == web && pages.get(web) == state && state.navigation == navigation && state.request == request;
    }

    private void cancel(State state) {
        if (state.timeout != null) main.removeCallbacks(state.timeout);
        state.timeout = null; state.pending = false;
    }

    String label() {
        State state = pages.get(active);
        return state == null || !Double.isFinite(state.percent) ? "—" : Math.round(state.percent) + "%";
    }

    String description() {
        State state = pages.get(active);
        String detail = state == null ? "打开网页后可调整" : !state.ready ? "等待网页加载" : state.message;
        return "已设置 " + preferred() + "% · 点当前比例恢复100%" + (detail.isEmpty() ? "" : "\n" + detail);
    }

    boolean enabled(int direction) {
        State state = pages.get(active);
        return state != null && state.ready && (direction == 0 || (direction < 0 ? preferred() > 25 : preferred() < 300));
    }

    boolean retryAvailable() {
        State state = pages.get(active);
        return state != null && state.ready && !state.pending && (!Double.isFinite(state.percent) || Math.abs(state.percent - preferred()) > .6);
    }

    void retry() { if (enabled(0)) refresh(); }

    void step(int direction) {
        if (!enabled(direction)) return;
        int before = preferred(), target = 100;
        if (direction > 0) {
            target = 300;
            for (int level : LEVELS) if (level > before) { target = level; break; }
        } else if (direction < 0) {
            target = 25;
            for (int i = LEVELS.length - 1; i >= 0; i--) if (LEVELS[i] < before) { target = LEVELS[i]; break; }
        }
        display.edit().putInt(KEY, target).apply(); refresh();
    }

    private void notifyActive(WebView web) { if (web == active) changed.run(); }
}
