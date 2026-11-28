package com.muse.workspace.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.webkit.WebBackForwardList;
import android.webkit.WebHistoryItem;
import android.webkit.WebView;
import java.util.ArrayList;
import java.util.Objects;
import java.util.WeakHashMap;

/** Native mobile viewport zoom. No DOM injection, CSS/layout zoom, or text scaling. */
final class WebPageZoom {
    private static final String KEY = "native-zoom-v1";
    private final SharedPreferences display;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<WebView, State> pages = new WeakHashMap<>();
    private final Runnable changed;
    private WebView active;

    private enum Navigation { AUTO, NEW, RELOAD, HISTORY }

    /** One native history slot, not a URL cache: repeated URLs have distinct entries. */
    private static final class Entry {
        long id;
        String url, originalUrl;
        float base = Float.NaN, scale = Float.NaN, restoreScale = Float.NaN;
        Entry(long id, WebHistoryItem item) { this.id = id; update(item); }
        void update(WebHistoryItem item) { url = item.getUrl(); originalUrl = item.getOriginalUrl(); }
        boolean matches(WebHistoryItem item) {
            return item != null && Objects.equals(url, item.getUrl()) && Objects.equals(originalUrl, item.getOriginalUrl());
        }
    }

    private static final class State {
        float scale = Float.NaN, base = Float.NaN;
        int navigation;
        boolean ready, touched, initializing, command;
        String message = "";
        Runnable settle, deadline;
        final ArrayList<Entry> history = new ArrayList<>();
        Entry entry;
        int index = -1, sourceIndex = -1, targetIndex = -1;
        long nextEntryId;
        Navigation requested = Navigation.AUTO, navigationKind = Navigation.AUTO;
        boolean navigating, restoring;
    }

    WebPageZoom(Context context, Runnable changed) {
        display = context.getSharedPreferences("muse-display", Context.MODE_PRIVATE);
        this.changed = changed;
        // CSS percentages have different semantics. Upgrade starts at the engine's default, once.
        if (!display.contains(KEY)) display.edit().remove("page-zoom-percent").putInt(KEY, 100).apply();
    }

    int preferred() { return Math.max(1, display.getInt(KEY, 100)); }

    void prepare(WebView web) {
        pages.put(web, new State());
        web.getSettings().setSupportZoom(true);
        web.getSettings().setBuiltInZoomControls(true);
        web.getSettings().setDisplayZoomControls(false);
        // Mobile browser semantics: honor a responsive viewport; fit wide/no-viewport pages initially.
        web.getSettings().setUseWideViewPort(true);
        web.getSettings().setLoadWithOverviewMode(true);
        web.setInitialScale(0);
        web.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                State state = pages.get(web);
                if (state != null) {
                    state.touched = true;
                    sample(web, state);
                    if (!valid(state.base)) state.base = state.scale;
                    cancelCommand(state); // Never restore a preference over a user's gesture.
                }
            }
            return false; // WebView owns all page gestures and focus.
        });
    }

    void activate(WebView web) { active = web; refresh(); }
    void deactivate() { active = null; }
    void forget(WebView web) {
        State state = pages.remove(web);
        if (state != null) cancel(state);
        if (active == web) active = null;
    }

    void saveBaseline(WebView web, android.os.Bundle bundle) {
        State state = pages.get(web);
        if (state == null) return;
        WebBackForwardList list = web.copyBackForwardList();
        ArrayList<android.os.Bundle> entries = new ArrayList<>();
        float density = web.getResources().getDisplayMetrics().density;
        for (int i = 0; i < list.getSize(); i++) {
            Entry entry = i < state.history.size() ? state.history.get(i) : null;
            android.os.Bundle saved = new android.os.Bundle();
            if (entry != null && entry.matches(list.getItemAtIndex(i))) {
                saved.putLong("id", entry.id);
                saved.putString("url", entry.url); saved.putString("original", entry.originalUrl);
                saved.putFloat("base", entry.base / density);
                saved.putFloat("scale", entry.scale / density);
            }
            entries.add(saved);
        }
        bundle.putParcelableArrayList("muse-native-history", entries);
    }

    void restoreBaseline(WebView web, android.os.Bundle bundle) {
        State state = pages.get(web);
        if (state == null) return;
        WebBackForwardList list = web.copyBackForwardList();
        ArrayList<android.os.Bundle> entries = bundle.getParcelableArrayList("muse-native-history");
        state.history.clear();
        if (entries != null) for (android.os.Bundle saved : entries) state.nextEntryId = Math.max(state.nextEntryId, saved.getLong("id"));
        float density = web.getResources().getDisplayMetrics().density;
        for (int i = 0; i < list.getSize(); i++) {
            Entry entry = new Entry(++state.nextEntryId, list.getItemAtIndex(i));
            if (entries != null && i < entries.size()) {
                android.os.Bundle saved = entries.get(i);
                if (Objects.equals(entry.url, saved.getString("url")) && Objects.equals(entry.originalUrl, saved.getString("original"))) {
                    entry.base = saved.getFloat("base", Float.NaN) * density;
                    entry.scale = entry.restoreScale = saved.getFloat("scale", Float.NaN) * density;
                    entry.id = saved.getLong("id", entry.id);
                    state.nextEntryId = Math.max(state.nextEntryId, entry.id);
                }
            }
            state.history.add(entry);
        }
        state.index = state.sourceIndex = state.targetIndex = list.getCurrentIndex();
        state.entry = state.index >= 0 && state.index < state.history.size() ? state.history.get(state.index) : null;
        state.base = state.entry == null ? Float.NaN : state.entry.base;
        state.navigating = state.restoring = true;
        state.navigationKind = Navigation.HISTORY;
    }

    void newNavigation(WebView web) { request(web, Navigation.NEW, -1); }
    void reload(WebView web) { request(web, Navigation.RELOAD, -1); }
    void back(WebView web) { request(web, Navigation.HISTORY, web.copyBackForwardList().getCurrentIndex() - 1); }

    private void request(WebView web, Navigation kind, int target) {
        State state = pages.get(web);
        if (state == null) return;
        if (state.ready && state.entry != null) state.entry.scale = state.scale;
        state.requested = kind; state.targetIndex = target;
    }

    void navigation(WebView web, String url) {
        State state = pages.get(web);
        if (state == null) return;
        cancel(state); state.navigation++;
        if (!state.navigating || state.requested != Navigation.AUTO) {
            state.navigationKind = state.requested;
            state.sourceIndex = state.index;
            state.entry = null;
        } // Redirects before commit belong to the same pending navigation/slot.
        state.requested = Navigation.AUTO;
        state.navigating = true;
        state.base = Float.NaN;
        state.scale = Float.NaN;
        state.ready = state.initializing = false;
        state.touched = false;
        state.message = "";
        notifyActive(web);
    }

    void historyChanged(WebView web, boolean reload) {
        State state = pages.get(web);
        if (state == null) return;
        syncHistory(web, state, reload);
        notifyActive(web);
    }

    /** Align with the public native list after commit, including truncation and redirects. */
    private void syncHistory(WebView web, State state, boolean reload) {
        WebBackForwardList list = web.copyBackForwardList();
        int index = list.getCurrentIndex(), size = list.getSize();
        if (index < 0 || index >= size) return;
        WebHistoryItem item = list.getItemAtIndex(index);
        boolean sameList = size == state.history.size();
        for (int i = 0; sameList && i < size; i++) sameList = state.history.get(i).matches(list.getItemAtIndex(i));
        Entry previous = index < state.history.size() ? state.history.get(index) : null;
        boolean sameDocument = !state.navigating;
        // Explicit loadUrl distinguishes a new same-URL forward slot from a native traversal.
        // Chromium can skip non-user-activated entries on Back. The committed native index wins.
        boolean traversal = state.navigationKind == Navigation.HISTORY
            || state.navigationKind == Navigation.AUTO && index != state.sourceIndex && sameList;
        boolean reuse = traversal || state.navigationKind == Navigation.RELOAD || reload
            || index == state.sourceIndex && previous != null && previous.matches(item);
        Entry entry;
        if (state.entry != null && state.index == index) {
            entry = state.entry; // repeated history/commit callback, or redirect updates this slot
        } else if ((sameDocument || reuse) && previous != null && previous.matches(item)
                && !(state.navigationKind == Navigation.NEW && index != state.sourceIndex)) {
            entry = previous;
            state.restoring = true;
        } else {
            entry = new Entry(++state.nextEntryId, item);
            if (sameDocument) { entry.base = state.base; entry.scale = state.scale; } // pushState/hash keeps this document's baseline
            state.restoring = sameDocument || traversal;
        }
        entry.update(item);
        ArrayList<Entry> aligned = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            Entry kept = i < state.history.size() ? state.history.get(i) : null;
            if (i == index) kept = entry;
            else if (kept == null || !kept.matches(list.getItemAtIndex(i))) kept = new Entry(++state.nextEntryId, list.getItemAtIndex(i));
            aligned.add(kept);
        }
        state.history.clear(); state.history.addAll(aligned);
        state.index = index; state.entry = entry;
        if (valid(entry.base) || state.restoring) state.base = entry.base;
        if (sameDocument) state.requested = Navigation.AUTO;
    }

    /** A visual-state acknowledgement, not onPageFinished alone, establishes native default 100%. */
    void ready(WebView web) {
        State state = pages.get(web);
        if (state == null || state.ready || state.initializing) return;
        state.initializing = true;
        int navigation = state.navigation;
        state.deadline = () -> {
            if (pages.get(web) != state || navigation != state.navigation || !state.initializing) return;
            state.initializing = false;
            state.message = "尚未确认原生视口；点重试读取，不刷新网页";
            notifyActive(web);
        };
        main.postDelayed(state.deadline, 1800);
        web.postVisualStateCallback(navigation, new WebView.VisualStateCallback() {
            @Override public void onComplete(long id) {
                if (pages.get(web) != state || navigation != state.navigation || !state.initializing) return;
                main.removeCallbacks(state.deadline); state.deadline = null;
                state.initializing = false;
                syncHistory(web, state, false);
                sample(web, state);
                if (!valid(state.base) && !state.restoring) state.base = state.scale;
                state.ready = valid(state.base);
                float restoreScale = state.entry == null ? Float.NaN : state.entry.restoreScale;
                if (state.ready && state.entry != null) {
                    state.entry.base = state.base; state.entry.scale = state.scale;
                    state.entry.restoreScale = Float.NaN;
                }
                state.message = state.ready ? "" : state.restoring ? "此历史项的初始视口未记录；仍可双指缩放" : "原生比例尚不可用；可重试读取";
                // Some providers restore wide-page history at a different scale. Reconcile once to
                // that entry's saved observation, absolutely; never multiply by the global preference.
                if (state.ready && !state.touched && valid(restoreScale) && Math.abs(restoreScale - state.scale) > .005f)
                    command(web, state, 100 * restoreScale / state.base, false);
                else if (state.ready && !state.restoring && !state.touched && preferred() != 100) command(web, state, preferred(), false);
                state.navigating = false; state.navigationKind = Navigation.AUTO;
                notifyActive(web);
            }
        });
    }

    void scaleChanged(WebView web, float scale) {
        State state = pages.get(web);
        if (state == null || !valid(scale)) return;
        state.scale = scale;
        rememberScale(state);
        notifyActive(web);
    }

    @SuppressWarnings("deprecation")
    private void sample(WebView web, State state) {
        // getScale is sampled only at a visual-state boundary/settle or UI read; callbacks remain live.
        float scale = web.getScale();
        if (valid(scale)) state.scale = scale;
        rememberScale(state);
    }

    private void rememberScale(State state) {
        if (state.ready && !state.navigating && state.requested == Navigation.AUTO && state.entry != null) state.entry.scale = state.scale;
    }

    void refresh() {
        State state = pages.get(active);
        if (state != null && state.ready) sample(active, state);
        notifyActive(active);
    }

    private static boolean valid(float scale) { return Float.isFinite(scale) && scale > 0; }
    private static float percent(State state) {
        return state != null && state.ready && valid(state.base) && valid(state.scale) ? 100 * state.scale / state.base : Float.NaN;
    }

    String label() {
        float percent = percent(pages.get(active));
        return Float.isFinite(percent) ? Math.round(percent) + "%" : "—";
    }

    String description() {
        State state = pages.get(active);
        String status = state == null ? "打开网页后可调整" : state.message;
        if (state != null && !state.ready && status.isEmpty()) status = state.initializing ? "正在读取原生视口" : "网页尚未就绪";
        return "100% = 本页原生初始视口；点比例复位\n双指与按钮共用原生缩放，范围由网页和引擎决定。"
            + "按钮保存实际比例供新页面使用；双指只改变当前页。\n不是电脑浏览器的排版缩放"
            + (status.isEmpty() ? "" : "\n" + status);
    }

    @SuppressWarnings("deprecation")
    boolean enabled(int direction) {
        State state = pages.get(active);
        return state != null && state.ready && !state.command
            && (direction == 0 || (direction < 0 ? active.canZoomOut() : active.canZoomIn()));
    }

    boolean retryAvailable() {
        State state = pages.get(active);
        return state != null && !state.ready && !state.initializing && !state.message.isEmpty();
    }
    void retry() { if (retryAvailable()) ready(active); }

    void step(int direction) {
        if (!enabled(direction)) return;
        State state = pages.get(active);
        sample(active, state);
        float current = percent(state);
        command(active, state, direction == 0 ? 100 : current * (direction > 0 ? 1.25f : .8f), true);
    }

    private void command(WebView web, State state, float target, boolean explicit) {
        cancelCommand(state);
        if (!valid(state.scale) || !valid(state.base)) return;
        int navigation = state.navigation;
        float factor = Math.max(.01f, Math.min(100, state.base * target / 100 / state.scale));
        state.command = true; state.message = "";
        try { web.zoomBy(factor); }
        catch (RuntimeException unavailable) { state.command = false; state.message = "此页不支持原生缩放"; notifyActive(web); return; }
        state.settle = () -> {
            if (pages.get(web) != state || state.navigation != navigation) return;
            state.command = false; state.settle = null;
            sample(web, state);
            float actual = percent(state);
            if (Float.isFinite(actual)) {
                // The only persisted value is the observed result, never the requested target.
                if (explicit) display.edit().putInt(KEY, Math.max(1, Math.round(actual))).apply();
                state.message = Math.abs(actual - target) > 2 ? "已到此页原生缩放边界；显示实际比例" : "";
            } else state.message = "原生比例未确认";
            notifyActive(web);
        };
        main.postDelayed(state.settle, 450);
        notifyActive(web);
    }

    private void cancelCommand(State state) {
        if (state.settle != null) main.removeCallbacks(state.settle);
        state.settle = null; state.command = false;
    }
    private void cancel(State state) {
        cancelCommand(state);
        if (state.deadline != null) main.removeCallbacks(state.deadline);
        state.deadline = null;
    }
    private void notifyActive(WebView web) { if (web == active) changed.run(); }
}
