package com.muse.workspace.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.TextView;
import static com.muse.workspace.mobile.MobileUi.*;

/** App-local, single touch target. Position is an edge and fraction of the safe area. */
final class AccountBubble extends FrameLayout {
    private final MobileUi ui;
    private final SharedPreferences prefs;
    private final RectF safe = new RectF();
    private final int slop;
    private final Runnable beforeDrag;
    private int edge; // left, right, top, bottom
    private float fraction;
    private float downX, downY, startX, startY;
    private boolean dragging, touching;
    private boolean studioPlacement;
    private String owner = "";
    private String ownerName = "";
    private AccountFace face;
    private final TextView status;

    AccountBubble(Context context, MobileUi ui, Runnable click, Runnable beforeDrag) {
        super(context);
        this.ui = ui;
        this.beforeDrag = beforeDrag;
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        edge = Math.max(0, Math.min(3, prefs.getInt("account-bubble-edge", 1)));
        fraction = Math.max(0, Math.min(1, prefs.getFloat("account-bubble-position", .35f)));
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setFocusable(true);
        setElevation(ui.dp(7));
        ui.touch(this, SURFACE, 99, LINE_STRONG, click);
        status = ui.meta("待同步", 8, MUTED);
        status.setGravity(Gravity.CENTER);
        status.setBackground(ui.shape(SURFACE, 6, LINE));
        status.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams badge = new LayoutParams(-2, ui.dp(14), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        status.setPadding(ui.dp(3), 0, ui.dp(3), 0);
        addView(status, badge);
    }

    void bind(AccountStore.Account account, boolean usable, QuotaSync quotas, boolean immersive) {
        String id = account == null ? "none" : account.id;
        AccountQuota quota = account == null ? null : quotas.value(id);
        String name = account == null ? "" : account.name;
        if (face == null || !owner.equals(id) || !ownerName.equals(name)) {
            if (face != null) removeView(face);
            owner = id;
            ownerName = name;
            face = new AccountFace(getContext(), ui, account, 36, false, usable, quota,
                account == null ? null : quotas.avatar(id));
            LayoutParams p = new LayoutParams(ui.dp(36), ui.dp(36), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            p.topMargin = ui.dp(3);
            addView(face, 0, p);
        } else {
            face.setQuota(quota, usable);
            face.setPhoto(account == null ? null : quotas.avatar(id));
        }
        String cached = AccountChoices.cachedLabel(quota, System.currentTimeMillis());
        status.setText(account == null ? "账号" : cached.isEmpty() ? AccountChoices.percent(quota) : cached);
        status.setTextColor(AccountChoices.tone(quota));
        setContentDescription("账号悬浮球，" + (account == null ? "未选择账号" : account.name + "，"
            + (quota == null ? "待同步" : quota.weekly(System.currentTimeMillis())))
            + "，点按快速切号" + (immersive ? "或退出沉浸" : "或进入沉浸") + "，可拖动贴边");
    }

    void fit(FrameLayout root, int topInset) {
        fit(root, topInset, root.getHeight() - root.getPaddingBottom(), false);
    }

    void fit(FrameLayout root, int topInset, int contentBottom, boolean studio) {
        if (studioPlacement != studio) {
            studioPlacement = studio;
            String prefix = studio ? "account-bubble-studio-" : "account-bubble-";
            edge = Math.max(0, Math.min(3, prefs.getInt(prefix + "edge", prefs.getInt("account-bubble-edge", 1))));
            fraction = Math.max(0, Math.min(1, prefs.getFloat(prefix + "position", prefs.getFloat("account-bubble-position", .35f))));
        }
        int size = ui.dp(48), gap = ui.dp(8);
        float left = root.getPaddingLeft() + gap, top = topInset + gap;
        safe.set(left, top, Math.max(left, root.getWidth() - root.getPaddingRight() - size - gap),
            Math.max(top, Math.min(contentBottom, root.getHeight() - root.getPaddingBottom()) - size - gap));
        // IME/rotation changes clamp the presentation, never overwrite the saved full-window position.
        touching = dragging = false;
        setPressed(false);
        place();
    }

    private void place() {
        setX(edge == 0 ? safe.left : edge == 1 ? safe.right : safe.left + safe.width() * fraction);
        setY(edge == 2 ? safe.top : edge == 3 ? safe.bottom : safe.top + safe.height() * fraction);
    }

    private void snap() {
        float x = getX(), y = getY();
        float[] distances = {x - safe.left, safe.right - x, y - safe.top, safe.bottom - y};
        edge = 0;
        for (int i = 1; i < distances.length; i++) if (distances[i] < distances[edge]) edge = i;
        fraction = edge < 2 ? (y - safe.top) / Math.max(1, safe.height()) : (x - safe.left) / Math.max(1, safe.width());
        fraction = Math.max(0, Math.min(1, fraction));
        // A Studio drag has its own memory; temporary composer/IME clamps never rewrite
        // the user's webpage edge/fraction. Returning to Web restores that saved placement.
        String prefix = studioPlacement ? "account-bubble-studio-" : "account-bubble-";
        prefs.edit().putInt(prefix + "edge", edge).putFloat(prefix + "position", fraction).apply();
        place();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touching = true; dragging = false;
                downX = event.getRawX(); downY = event.getRawY(); startX = getX(); startY = getY();
                setPressed(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!touching) return true;
                float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                if (!dragging && dx * dx + dy * dy > slop * slop) {
                    dragging = true; setPressed(false); beforeDrag.run();
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) {
                    setX(Math.max(safe.left, Math.min(safe.right, startX + dx)));
                    setY(Math.max(safe.top, Math.min(safe.bottom, startY + dy)));
                }
                return true;
            case MotionEvent.ACTION_UP:
                setPressed(false);
                if (touching) { if (dragging) snap(); else performClick(); }
                touching = dragging = false;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                // A second pointer cancels this entire sequence; its final UP is not a click.
                setPressed(false);
                if (dragging) place();
                touching = dragging = false;
                return true;
            default: return true;
        }
    }

    @Override public boolean performClick() { return super.performClick(); }
}
