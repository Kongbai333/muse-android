package com.muse.workspace.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;
import java.util.WeakHashMap;

/** Foreground native viewport scale. Stored intent is never an engine acknowledgement. */
final class WebPageZoom {
    private static final int[] LEVELS = {25, 33, 50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200, 250, 300};
    private static final String KEY = "page-zoom-percent";
    private final SharedPreferences display;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<WebView, State> pages = new WeakHashMap<>();
    private final Runnable changed;
    private WebView active;
    private int preferenceRevision;

    private static final class State {
        float percent = Float.NaN;
        int navigation, failedTarget = -1, attemptedTarget = -1, explicitRevision, rollbackTarget;
        boolean ready, wanted, explicit, retryOnly, restoreOnVisit;
        long serial;
        Flight flight;
        Runnable sampling;
        String message = "";
    }

    /** One bounded observation window, not an engine completion receipt. */
    private static final class Flight {
        final int navigation, target, preferenceRevision, fallback;
        final long serial;
        final boolean explicit;
        Runnable notice;
        Flight(State state, int target, int revision, int fallback, boolean explicit) {
            this.navigation = state.navigation; this.serial = ++state.serial;
            this.target = target; this.preferenceRevision = revision; this.fallback = fallback;
            this.explicit = explicit;
        }
    }

    WebPageZoom(Context context, Runnable changed) {
        display = context.getSharedPreferences("muse-display", Context.MODE_PRIVATE);
        this.changed = changed;
    }

    int preferred() {
        int value = display.getInt(KEY, 100);
        return value >= 25 && value <= 300 ? value : 100;
    }

    void prepare(WebView web) {
        pages.put(web, new State());
        web.getSettings().setSupportZoom(true);
        web.getSettings().setBuiltInZoomControls(true);
        web.getSettings().setDisplayZoomControls(false);
        // Keep the pre-feature wideViewport and initialScale defaults, including at 100%.
    }

    void activate(WebView web) {
        if (active != web) pauseSampling(pages.get(active));
        active = web;
        State state = pages.get(web);
        if (state != null) {
            state.wanted |= display.contains(KEY);
            applyWanted(web, state);
        }
        notifyActive(web);
    }

    void deactivate() { pauseSampling(pages.get(active)); active = null; }

    void forget(WebView web) {
        State state = pages.remove(web);
        if (state != null) { cancelSampling(state); cancelNotice(state.flight); }
        if (active == web) active = null;
    }

    void navigation(WebView web) {
        State state = pages.get(web);
        if (state == null) return;
        cancelSampling(state); cancelNotice(state.flight);
        state.flight = null; // New document is a new logical observation boundary, not native cancellation.
        state.navigation++;
        state.ready = false; state.percent = Float.NaN;
        state.attemptedTarget = state.failedTarget = -1;
        state.retryOnly = state.restoreOnVisit = false;
        state.wanted = display.contains(KEY); state.explicit = false;
        state.message = "";
        notifyActive(web);
    }

    void ready(WebView web) {
        State state = pages.get(web);
        if (state == null || state.ready) return;
        state.ready = true;
        // Initial display snapshot. Each actual operation separately recalibrates below.
        state.percent = read(web);
        state.wanted |= display.contains(KEY);
        applyWanted(web, state);
        notifyActive(web);
    }

    void scaleChanged(WebView web, float scale) {
        State state = pages.get(web);
        if (state == null || !state.ready || !Float.isFinite(scale) || scale <= 0) return;
        Flight sent = state.flight;
        state.percent = scale * 100f / density(web);
        if (sent != null && sent.navigation == state.navigation) {
            // A different valid value can be a limit or a gesture. End observation either way,
            // without inferring a hard bound, writing preferences, or repeating the old target.
            finishObservation(web, state, sent, near(state.percent, sent.target));
        } else if (state.sampling == null) {
            if (near(state.percent, preferred())) state.retryOnly = false;
            state.restoreOnVisit = !state.retryOnly && !near(state.percent, preferred());
            state.message = state.retryOnly ? "当前比例与设置不同，可重试或复位" : "";
        }
        notifyActive(web);
    }

    String label() {
        State state = pages.get(active);
        return state == null || !Float.isFinite(state.percent) ? "—" : Math.round(state.percent) + "%";
    }

    String description() {
        State state = pages.get(active);
        String detail = state == null ? "打开网页后可调整" : !state.ready ? "等待网页加载" : state.message;
        return "已设置 " + preferred() + "% · 点当前比例恢复100%" + (detail.isEmpty() ? "" : "\n" + detail);
    }

    boolean enabled(int direction) {
        State state = pages.get(active);
        if (state == null || !state.ready) return false;
        // These bounds describe the preference menu, not inferred page/provider limits.
        // New actions may coalesce during the short observation window, then execute once.
        return direction == 0 || (direction < 0 ? preferred() > 25 : preferred() < 300);
    }

    boolean retryAvailable() {
        State state = pages.get(active);
        return state != null && state.ready && state.flight == null && state.sampling == null
            && (state.retryOnly || !Float.isFinite(state.percent) || !near(state.percent, preferred()));
    }

    void retry() { if (enabled(0)) choose(preferred()); }

    void step(int direction) {
        State state = pages.get(active);
        if (state == null || !enabled(direction)) return;
        int before = preferred(), target = 100;
        if (direction > 0) {
            target = 300;
            for (int level : LEVELS) if (level > before) { target = level; break; }
        } else if (direction < 0) {
            target = 25;
            for (int i = LEVELS.length - 1; i >= 0; i--) if (LEVELS[i] < before) { target = LEVELS[i]; break; }
        }
        choose(target);
    }

    private void choose(int target) {
        State state = pages.get(active);
        if (state == null || !state.ready) return;
        int before = preferred();
        cancelSampling(state);
        state.explicitRevision = ++preferenceRevision; state.rollbackTarget = before;
        display.edit().putInt(KEY, target).apply(); // Explicit requested preference, not actual scale.
        state.wanted = state.explicit = true;
        applyWanted(active, state);
        notifyActive(active);
    }

    private void applyWanted(WebView web, State state) {
        if (web != active || !state.ready || !state.wanted) return;
        if (state.flight != null) {
            state.message = "正在观察网页比例，随后应用新设置";
            return;
        }
        if (state.sampling != null) return;
        final int target = preferred(), revision = preferenceRevision, navigation = state.navigation;
        final boolean explicit = state.explicit && state.explicitRevision == revision;
        final int fallback = state.rollbackTarget;
        if (!explicit && state.attemptedTarget == target && !state.restoreOnVisit) {
            state.wanted = state.explicit = false; return;
        }
        final long serial = ++state.serial;
        state.wanted = false; state.restoreOnVisit = false;
        state.message = "正在读取当前比例";
        // Two successive UI-thread snapshots, at most three samples. This is practical calibration,
        // not proof that all renderer/compositor work has completed. Never loop indefinitely.
        state.sampling = new Runnable() {
            int count;
            float previous = Float.NaN;
            @Override public void run() {
                if (pages.get(web) != state || state.sampling != this || state.navigation != navigation
                    || state.serial != serial || web != active) return;
                if (revision != preferenceRevision) {
                    state.sampling = null; state.wanted = true; state.explicit = false;
                    applyWanted(web, state); return;
                }
                float current = read(web); count++;
                if (Float.isFinite(current) && current > 0 && Float.isFinite(previous)
                    && Math.abs(current - previous) <= .1f) {
                    state.sampling = null; state.percent = current;
                    send(web, state, target, revision, fallback, explicit);
                    return;
                }
                previous = current;
                if (count < 3) main.postDelayed(this, 16);
                else {
                    state.sampling = null; state.percent = current; state.explicit = false;
                    state.attemptedTarget = target; state.retryOnly = true;
                    state.message = "网页比例尚未稳定，可重试";
                    notifyActive(web);
                }
            }
        };
        state.sampling.run();
    }

    private void send(WebView web, State state, int target, int revision, int fallback, boolean explicit) {
        state.attemptedTarget = target;
        state.wanted = state.explicit = false;
        if (near(state.percent, target)) {
            state.failedTarget = -1; state.retryOnly = false; state.message = "";
            notifyActive(web); return;
        }
        if (!explicit && state.failedTarget == target) {
            state.retryOnly = true; state.message = "此网页调整失败，可重试";
            notifyActive(web); return;
        }
        if (explicit) state.failedTarget = -1;
        // Avoid a relative request when the provider reports this direction unavailable.
        // This is an advisory snapshot only:
        // never cache it as a bound or disable the settings controls based on it.
        if (!canAttempt(web, target > state.percent)) {
            state.retryOnly = true;
            state.message = "网页暂未允许此方向，可重试或复位";
            notifyActive(web); return;
        }
        Flight sent = new Flight(state, target, revision, fallback, explicit);
        state.flight = sent; state.retryOnly = false;
        state.message = "等待网页响应";
        sent.notice = () -> {
            if (pages.get(web) != state || state.flight != sent || state.serial != sent.serial
                || state.navigation != sent.navigation) return;
            // Expiry opens explicit retry. It neither proves failure/limits nor changes intent.
            finishObservation(web, state, sent, false);
            notifyActive(web);
        };
        try {
            web.zoomBy(Math.max(.01f, Math.min(100f, target / state.percent)));
            if (state.flight == sent) main.postDelayed(sent.notice, 450);
        } catch (RuntimeException unsupported) {
            if (state.flight == sent) { cancelNotice(sent); state.flight = null; }
            if (sent.explicit && preferenceRevision == sent.preferenceRevision) {
                display.edit().putInt(KEY, sent.fallback).apply(); preferenceRevision++;
            }
            state.wanted = state.explicit = false;
            state.failedTarget = sent.target;
            state.retryOnly = true;
            state.message = "调整失败，可重试或复位";
        }
        notifyActive(web);
    }

    private void finishObservation(WebView web, State state, Flight sent, boolean matched) {
        if (state.flight != sent || state.navigation != sent.navigation) return;
        cancelNotice(sent); state.flight = null;
        state.retryOnly = !matched;
        state.message = matched ? "" : "尚未确认设置比例，可重试或复位";
        if (state.wanted && (state.explicit || preferred() != sent.target)) applyWanted(web, state);
        else state.wanted = state.explicit = false;
    }

    private void cancelSampling(State state) {
        if (state.sampling != null) { main.removeCallbacks(state.sampling); state.sampling = null; }
    }

    private void pauseSampling(State state) {
        if (state != null && state.sampling != null) { cancelSampling(state); state.wanted = true; }
    }

    private void cancelNotice(Flight sent) {
        if (sent != null && sent.notice != null) { main.removeCallbacks(sent.notice); sent.notice = null; }
    }
    private void notifyActive(WebView web) { if (web == active) changed.run(); }
    private static boolean near(float actual, int target) { return Math.abs(actual - target) <= .6f; }
    private static float density(WebView web) { return web.getResources().getDisplayMetrics().density; }

    @SuppressWarnings("deprecation")
    private static boolean canAttempt(WebView web, boolean increase) {
        try { return increase ? web.canZoomIn() : web.canZoomOut(); }
        catch (RuntimeException unavailable) { return true; } // Let the actual operation report failure.
    }

    @SuppressWarnings("deprecation")
    private static float read(WebView web) {
        try {
            float scale = web.getScale();
            return Float.isFinite(scale) && scale > 0 ? scale * 100f / density(web) : Float.NaN;
        } catch (RuntimeException unavailable) { return Float.NaN; }
    }
}
