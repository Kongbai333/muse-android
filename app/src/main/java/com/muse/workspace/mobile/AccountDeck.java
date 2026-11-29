package com.muse.workspace.mobile;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.view.animation.PathInterpolator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import static com.muse.workspace.mobile.MobileUi.*;

/** Current account details, compact account rows and an initially collapsed spent group. */
final class AccountDeck extends FrameLayout {
    interface Host {
        boolean switchAccount(AccountStore.Account account);
        void openAccount(AccountStore.Account account);
        void refreshAccount(AccountStore.Account account);
        void editAccount(AccountStore.Account account);
        void deleteAccount(AccountStore.Account account);
        void notice(String text);
    }
    private static final String GRID_KEY = "account-deck-grid";
    private final MobileUi ui;
    private final Host host;
    private final ProxyStore proxies;
    private final HashMap<String, Card> cards = new HashMap<>();
    private final ArrayList<Card> order = new ArrayList<>();
    private final LinearLayout liveLabel, outLabel;
    private final TextView liveText, spreadToggle, outText, outToggle;
    private final View outChevron;
    private QuotaSync quotas;
    private Predicate<AccountStore.Account> usable = account -> true;
    private String currentId = "", menuId = "";
    private boolean grid, outExpanded, menuWasOpen, detailsWereOpen;
    private int liveY, outY;
    private androidx.appcompat.app.AlertDialog actionMenu, quotaDialog;
    private final HashMap<String, Float> previousY = new HashMap<>();
    private ValueAnimator promotion;
    private boolean promoteAfterLayout;
    private float quotaFraction = 1f;

    AccountDeck(Context context, MobileUi ui, Host host, ProxyStore proxies) {
        super(context);
        this.ui = ui; this.host = host; this.proxies = proxies;
        grid = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(GRID_KEY, false);
        liveLabel = ui.row();
        liveLabel.setPadding(ui.dp(4), 0, 0, 0);
        liveText = ui.meta("", 10, MUTED);
        liveLabel.addView(liveText, new LinearLayout.LayoutParams(0, -2, 1));
        spreadToggle = ui.meta("", 10, TEXT2);
        spreadToggle.setGravity(Gravity.CENTER);
        spreadToggle.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        ui.touch(spreadToggle, Color.TRANSPARENT, R_SM, 0, this::toggleGrid);
        liveLabel.addView(spreadToggle, new LinearLayout.LayoutParams(-2, -1));
        addView(liveLabel);
        outLabel = ui.column();
        View divider = new View(context); divider.setBackgroundColor(LINE);
        outLabel.addView(divider, new LinearLayout.LayoutParams(-1, ui.dp(1)));
        LinearLayout outRow = ui.row(); outRow.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        outText = ui.single(ui.meta("", 10, MUTED)); outRow.addView(outText, new LinearLayout.LayoutParams(0, -2, 1));
        outToggle = ui.meta("", 10, MUTED); outRow.addView(outToggle);
        outChevron = ui.iconView(R.drawable.ic_chevron_down, MUTED, 12);
        LinearLayout.LayoutParams arrowPosition = new LinearLayout.LayoutParams(ui.dp(12), ui.dp(12)); arrowPosition.setMarginStart(ui.dp(4));
        outRow.addView(outChevron, arrowPosition);
        LinearLayout.LayoutParams outPosition = new LinearLayout.LayoutParams(-1, ui.rowHeight(30)); outPosition.topMargin = ui.dp(8);
        outLabel.addView(outRow, outPosition);
        ui.touch(outLabel, Color.TRANSPARENT, 8, 0, () -> { outExpanded = !outExpanded; resort(); requestLayout(); });
        addView(outLabel);
    }

    void bind(List<AccountStore.Account> accounts, AccountStore.Account current,
              Predicate<AccountStore.Account> usable, QuotaSync quotas) {
        this.usable = usable; this.quotas = quotas;
        String nextId = current == null ? "" : current.id;
        if (!currentId.equals(nextId)) {
            previousY.clear();
            if (!currentId.isEmpty() && isShown() && isLaidOut() && ValueAnimator.areAnimatorsEnabled())
                for (Card card : order) if (card.getVisibility() == VISIBLE) previousY.put(card.id, card.getY());
            settlePositions();
            promoteAfterLayout = !previousY.isEmpty();
        }
        currentId = nextId;
        HashSet<String> alive = new HashSet<>();
        int index = 0;
        for (AccountStore.Account account : accounts) {
            alive.add(account.id);
            Card card = cards.get(account.id);
            if (card == null) { card = new Card(account.id); cards.put(account.id, card); addView(card); }
            card.account = account; card.listIndex = index++; card.bind();
        }
        for (String id : new ArrayList<>(cards.keySet())) if (!alive.contains(id)) removeView(cards.remove(id));
        resort(); requestLayout();
    }

    void updateQuota(String id) {
        Card card = cards.get(id);
        if (card == null || quotas == null) return;
        card.bind(); resort(); requestLayout();
    }
    void updateAvatar(String id, Bitmap image) {
        Card card = cards.get(id);
        if (card != null && card.ring != null) card.ring.setPhoto(image);
    }
    record Anchor(String id, int slot, int offset) { }
    Anchor anchor(int position) {
        Card first = null;
        for (Card card : order) {
            if (card.getVisibility() == GONE) continue;
            if (first == null) first = card;
            if (card.targetY > position) break;
            if (card.targetY != first.targetY) first = card;
        }
        return first == null ? new Anchor("", 0, 0) : new Anchor(first.id, order.indexOf(first), position - first.targetY);
    }
    int position(Anchor anchor) {
        if (order.isEmpty()) return 0;
        Card card = cards.get(anchor.id());
        if (card == null) card = order.get(Math.max(0, Math.min(order.size() - 1, anchor.slot())));
        if (card.getVisibility() == GONE) return outY;
        return card.targetY + Math.min(anchor.offset(), Math.max(0, card.getMeasuredHeight() - 1));
    }
    String currentId() { return currentId; }
    void settlePositions() {
        promoteAfterLayout = false;
        if (promotion != null) { promotion.cancel(); promotion = null; }
        quotaFraction = 1f;
        for (Card card : cards.values()) {
            card.setTranslationY(0); card.setScaleX(1); card.setScaleY(1);
            card.setAlpha(card.sunk() && !card.active ? .65f : 1f);
            card.quotaFrame(1f);
        }
    }
    void restoreDetailsFrom(AccountDeck previous) {
        outExpanded = previous.outExpanded; resort(); requestLayout();
        Card card = cards.get(previous.menuId);
        if (card == null) return;
        if (previous.detailsWereOpen || previous.quotaDialog != null && previous.quotaDialog.isShowing()) showQuota(card);
        else if (previous.menuWasOpen || previous.actionMenu != null && previous.actionMenu.isShowing()) menu(card);
    }
    private void toggleGrid() {
        settlePositions();
        grid = !grid;
        getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(GRID_KEY, grid).apply();
        for (Card card : cards.values()) card.bind();
        resort(); requestLayout(); // Sidebar restores an account anchor, never the old pixel position.
    }
    private void resort() {
        Card active = cards.get(currentId);
        ArrayList<Card> live = new ArrayList<>(), spent = new ArrayList<>();
        for (Card card : cards.values()) if (card != active) (card.sunk() ? spent : live).add(card);
        live.sort((a, b) -> {
            if ((a.quota != null) != (b.quota != null)) return a.quota != null ? -1 : 1;
            int byUse = Double.compare(a.quota == null || a.quota.used() == null ? 0 : a.quota.used(),
                b.quota == null || b.quota.used() == null ? 0 : b.quota.used());
            return byUse == 0 ? Integer.compare(a.listIndex, b.listIndex) : byUse;
        });
        spent.sort((a, b) -> Integer.compare(a.listIndex, b.listIndex));
        order.clear();
        if (active != null) order.add(active);
        order.addAll(live); order.addAll(spent);
        for (Card card : order) card.setVisibility(card != active && card.sunk() && !outExpanded ? GONE : VISIBLE);
        liveLabel.setVisibility(live.isEmpty() ? GONE : VISIBLE);
        liveText.setText("可切换 " + live.size());
        spreadToggle.setText(grid ? "切单列" : "切双列");
        spreadToggle.setContentDescription(spreadToggle.getText());
        outLabel.setVisibility(spent.isEmpty() ? GONE : VISIBLE);
        outText.setText("已用完 / 不可用 " + spent.size());
        outToggle.setText(outExpanded ? "收起" : "展开"); outChevron.setRotation(outExpanded ? 180 : 0);
        outLabel.setContentDescription(outText.getText() + "，" + outToggle.getText());
    }
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), gap = ui.dp(6), y = 0, column = 0, rowHeight = 0;
        int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        liveLabel.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ui.rowHeight(19), MeasureSpec.EXACTLY));
        outLabel.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ui.rowHeight(30) + ui.dp(9), MeasureSpec.EXACTLY));
        boolean liveStarted = false, outStarted = false;
        for (Card card : order) {
            if (card.active) {
                card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), free);
                card.targetX = card.targetY = 0; y = card.getMeasuredHeight(); continue;
            }
            if (card.sunk() && !outStarted) {
                if (column != 0) { y += rowHeight + gap; column = 0; }
                outY = y + ui.dp(10); y = outY + outLabel.getMeasuredHeight(); outStarted = true;
            } else if (!card.sunk() && !liveStarted) {
                liveY = y + ui.dp(10); y = liveY + liveLabel.getMeasuredHeight() + ui.dp(4); liveStarted = true;
            }
            if (card.getVisibility() == GONE) { card.targetY = outY; continue; }
            boolean tiled = grid && !card.sunk();
            int cellWidth = tiled ? (width - gap) / 2 : width;
            int height = ui.rowHeight(card.sunk() ? 34 : tiled ? 46 : 42);
            card.setMinimumHeight(height);
            card.measure(MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY), free);
            height = card.getMeasuredHeight();
            card.targetX = tiled ? column * (cellWidth + gap) : 0; card.targetY = y; rowHeight = height;
            if (tiled && column == 0) column = 1;
            else { y += height + (tiled ? gap : ui.dp(2)); column = 0; }
        }
        if (column != 0) y += rowHeight;
        setMeasuredDimension(width, y);
    }
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        liveLabel.layout(0, liveY, r - l, liveY + liveLabel.getMeasuredHeight());
        outLabel.layout(0, outY, r - l, outY + outLabel.getMeasuredHeight());
        for (Card card : order) if (card.getVisibility() != GONE)
            card.layout(card.targetX, card.targetY, card.targetX + card.getMeasuredWidth(), card.targetY + card.getMeasuredHeight());
        if (promoteAfterLayout) animatePromotion();
    }

    private void animatePromotion() {
        promoteAfterLayout = false;
        if (!isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) { settlePositions(); return; }
        Card selected = cards.get(currentId);
        if (selected == null) return;
        HashMap<Card, Float> offsets = new HashMap<>();
        ArrayList<View> neighbors = new ArrayList<>(order);
        neighbors.add(liveLabel); neighbors.add(outLabel);
        for (Card card : order) if (card != selected && card.getVisibility() == VISIBLE) {
            float offset = previousY.getOrDefault(card.id, (float) card.getTop()) - card.getTop();
            float up = ui.dp(32), down = ui.dp(32);
            for (View neighbor : neighbors) {
                if (neighbor == card || neighbor.getVisibility() != VISIBLE
                    || neighbor.getRight() <= card.getLeft() || neighbor.getLeft() >= card.getRight()) continue;
                // Each adjacent row gets at most half the gap, so opposing movements cannot
                // overlap their transformed touch rectangles. Reserve the active card's pop.
                float reserve = neighbor == selected ? ui.dp(8) : 0;
                if (neighbor.getBottom() <= card.getTop())
                    up = Math.min(up, Math.max(0, (card.getTop() - neighbor.getBottom() - reserve) / 2f));
                if (neighbor.getTop() >= card.getBottom())
                    down = Math.min(down, Math.max(0, (neighbor.getTop() - card.getBottom() - reserve) / 2f));
            }
            offsets.put(card, Math.max(-up, Math.min(down, offset)));
        }
        previousY.clear();
        PathInterpolator ease = new PathInterpolator(.2f, .8f, .2f, 1f);
        promotion = ValueAnimator.ofFloat(0, 1); promotion.setDuration(500);
        promotion.setInterpolator(new android.view.animation.LinearInterpolator());
        java.util.function.Consumer<Float> frame = fraction -> {
            float move = ease.getInterpolation(Math.min(1f, fraction * 500f / 360f));
            for (var entry : offsets.entrySet()) entry.getKey().setTranslationY(entry.getValue() * (1f - move));
            selected.setTranslationY(ui.dp(6) * (1f - move));
            selected.setAlpha(.72f + .28f * move);
            float size = move < .55f ? .975f + .037f * move / .55f : 1.012f - .012f * (move - .55f) / .45f;
            selected.setScaleX(size); selected.setScaleY(size);
            quotaFraction = 1f - (float) Math.pow(1f - fraction, 3);
            selected.quotaFrame(quotaFraction);
        };
        frame.accept(0f);
        promotion.addUpdateListener(value -> frame.accept((float) value.getAnimatedValue()));
        promotion.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (promotion == animation) { frame.accept(1f); promotion = null; }
            }
        });
        promotion.start();
    }
    private void tap(Card card) {
        if (card.active) { host.openAccount(card.account); return; }
        if (card.sunk()) {
            card.shake();
            host.notice("「" + card.account.name + "」" + (!card.usable ? "需要更新 Android System WebView 后才能使用。" : "本周额度已用完"));
        } else host.switchAccount(card.account);
    }
    private void menu(Card card) {
        if (actionMenu != null) actionMenu.dismiss();
        card.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        menuId = card.id;
        CharSequence[] actions = card.usable ? new CharSequence[]{"刷新额度", "编辑账号", "额度明细", "删除账号"} : new CharSequence[]{"额度明细", "删除账号"};
        actionMenu = MobileUi.dialog(getContext()).setTitle(card.account.name).setItems(actions, (dialog, which) -> {
            if (cards.get(card.id) != card) return;
            switch (actions[which].toString()) {
                case "刷新额度" -> host.refreshAccount(card.account);
                case "编辑账号" -> host.editAccount(card.account);
                case "额度明细" -> showQuota(card);
                case "删除账号" -> host.deleteAccount(card.account);
            }
        }).show();
        actionMenu.setOnDismissListener(ignored -> actionMenu = null);
    }
    private void showQuota(Card card) {
        menuId = card.id;
        AccountCardState saved = quotas.card(card.id);
        long now = System.currentTimeMillis();
        AccountQuota data = saved.quota(now);
        String reset = data == null ? "" : data.resetLabel(now);
        String detail = "周额度：" + (data == null ? "待获取" : data.weekly(now)) + AccountCardLabels.time(saved.observed("usage"))
            + (reset.isEmpty() ? "" : "\n" + reset) + "\n同步状态：" + quotas.state(card.id)
            + "\n\n" + AccountCardLabels.extraDetails(saved) + "\n\n" + AccountCardLabels.inviteDetails(saved);
        quotaDialog = MobileUi.dialog(getContext()).setTitle(card.account.name + " · 额度明细").setMessage(detail).setPositiveButton("关闭", null).show();
        quotaDialog.setOnDismissListener(ignored -> quotaDialog = null);
    }
    @Override protected void onDetachedFromWindow() {
        settlePositions();
        menuWasOpen = actionMenu != null && actionMenu.isShowing(); detailsWereOpen = quotaDialog != null && quotaDialog.isShowing();
        if (actionMenu != null) actionMenu.dismiss();
        if (quotaDialog != null) quotaDialog.dismiss();
        super.onDetachedFromWindow();
    }

    private final class Card extends LinearLayout {
        final String id;
        AccountStore.Account account;
        AccountQuota quota;
        AccountFace ring;
        TextView percentage;
        View ticks;
        int listIndex, targetX, targetY;
        boolean active, usable, exhausted;
        ObjectAnimator motion;
        Card(String id) {
            super(AccountDeck.this.getContext()); this.id = id;
            setOrientation(VERTICAL); setGravity(Gravity.CENTER_VERTICAL);
            setOnClickListener(view -> tap(this)); setOnLongClickListener(view -> { menu(this); return true; });
        }
        boolean sunk() { return !usable || exhausted; }
        void bind() {
            removeAllViews(); ticks = null; active = id.equals(currentId); usable = AccountDeck.this.usable.test(account);
            AccountCardState saved = quotas.card(id);
            long now = System.currentTimeMillis(); quota = saved.quota(now);
            exhausted = quota != null && quota.currentWeek(now) && quota.used() != null && quota.used() >= 100;
            boolean tiled = grid && !active && !sunk(), out = sunk() && !active;
            if (!active || promotion == null || !promotion.isRunning()) setAlpha(out ? .65f : 1f);
            setMinimumHeight(active ? ui.rowHeight(124) : 0);
            setPadding(ui.dp(active ? 10 : 8), ui.dp(active ? 10 : 0), ui.dp(active ? 10 : 8), ui.dp(active ? 10 : 0));
            setBackground(ui.touchable(active ? ACTIVE_CARD : tiled ? RAISED : Color.TRANSPARENT, out ? 8 : 12, active ? LINE_STRONG : tiled ? LINE : 0));
            setElevation(active ? ui.dp(1) : 0);
            LinearLayout head = ui.row();
            int faceSize = active ? 32 : out ? 18 : tiled ? 20 : 24;
            ring = new AccountFace(getContext(), ui, account, faceSize, active, usable, quota, quotas.avatar(id));
            head.addView(ring, new LayoutParams(ui.dp(faceSize), ui.dp(faceSize)));
            LinearLayout words = ui.column();
            words.setPadding(ui.dp(active ? 10 : tiled ? 6 : 8), 0, ui.dp(4), 0);
            TextView name = ui.single(ui.text(account.name, active ? 13.5f : tiled || out ? 12 : 12.5f, out ? MUTED : INK, active ? SEMIBOLD : out ? REGULAR : MEDIUM));
            LinearLayout names = ui.accountName(name, !tiled && !out ? saved.plan() : "", active ? 9.5f : 8.5f, active ? TEXT2 : MUTED, active ? 6 : 4);
            words.addView(names, new LayoutParams(-1, -2));
            if (!tiled && !out) {
                ProxyProfile route = proxies.find(account.proxyId());
                String label = !usable ? "需更新 WebView" : route == null ? account.networkLabel(proxies) : route.scheme.toUpperCase(Locale.ROOT) + " · " + route.name;
                String cached = AccountChoices.cachedLabel(quota, now);
                if (!active && !cached.isEmpty()) label = cached + " · " + label;
                ui.block(words, ui.single(ui.meta(label, active ? 9.5f : 9, MUTED)), 2);
            }
            head.addView(words, new LayoutParams(0, -2, 1));
            int tone = !usable || quota == null || exhausted ? MUTED : quotaColor(quota.used() == null ? 0d : quota.used());
            String percent = !usable ? "不可用" : quota == null ? "待同步" : quota.used() == null ? "不限" : exhausted ? "用完" : Math.round(quota.used()) + "%";
            LinearLayout numbers = ui.column(); numbers.setGravity(Gravity.END);
            percentage = ui.single(out ? ui.meta(percent, 10, tone) : ui.metaStrong(percent, active ? 15 : tiled ? 10.5f : 11.5f, tone));
            if (!active && !tiled && !out) {
                // Keep glyph overhang inside the view; aligning the text itself to END clips it.
                percentage.setGravity(Gravity.START);
                percentage.setMinWidth((int) Math.ceil(percentage.getPaint().measureText(percent)) + ui.dp(1));
                numbers.addView(percentage, new LayoutParams(-2, -2));
            } else numbers.addView(percentage);
            String cached = AccountChoices.cachedLabel(quota, now);
            if (tiled && !cached.isEmpty()) ui.block(numbers, ui.meta(cached, 8, MUTED), 1);
            if (!active && !tiled && !out) {
                LayoutParams p = new LayoutParams(ui.dp(36), ui.dp(2.5f)); p.topMargin = ui.dp(4);
                numbers.addView(ui.miniProgress(quota == null ? null : quota.used(), quota != null), p);
            }
            head.addView(numbers, new LayoutParams(!active && !tiled && !out ? ui.dp(44) : -2, -2));
            if (active || !tiled && !out) {
                android.widget.ImageButton more = ui.compactIconButton(active ? R.drawable.ic_more : R.drawable.ic_more_vertical, "账号操作 · " + account.name, MUTED, () -> menu(this));
                more.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER); more.setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5));
                LayoutParams p = new LayoutParams(ui.dp(24), ui.dp(28)); p.setMarginStart(ui.dp(4)); head.addView(more, p);
            }
            addView(head, new LayoutParams(-1, -2));
            if (tiled) {
                LayoutParams p = new LayoutParams(-1, ui.dp(2.5f)); p.topMargin = ui.dp(4);
                addView(ui.miniProgress(quota == null ? null : quota.used(), quota != null), p);
            }
            if (active) details(saved, now);
            if (active && promotion != null && promotion.isRunning()) quotaFrame(quotaFraction);
            setContentDescription(account.name + "，" + percent + "，" + (quota == null ? quotas.state(id) : quota.weekly(now))
                + (active ? "，当前账号，点按打开网页" : sunk() ? "，不可切换" : "，点按切换") + "，长按查看账号操作");
        }
        private void details(AccountCardState saved, long now) {
            ticks = ui.tickBar(); MobileUi.setTicks(ticks, quota == null ? null : quota.used(), quota != null);
            LayoutParams tickPos = new LayoutParams(-1, ui.dp(6)); tickPos.topMargin = ui.dp(8); addView(ticks, tickPos);
            LinearLayout info = ui.row();
            String reset = quota == null ? "待同步" : quota.used() == null ? "不限量" : quota.resetLabel(now)
                + (quota.resetLabel(now).isEmpty() ? "" : " · ") + quotaLevel(quota.used());
            if (quota != null && !quota.currentWeek(now)) reset = "上次 · " + reset;
            info.addView(ui.single(ui.meta(reset, 9.5f, MUTED)), new LayoutParams(0, -2, 1));
            boolean remaining = saved.extraRemaining() != null && saved.extraRemaining() > 0;
            String extraLabel = AccountCardLabels.extra(saved);
            TextView extra = ui.single(ui.meta(extraLabel, 9.5f, MUTED)); extra.setMaxWidth(ui.dp(134));
            if (remaining) { String value = extraLabel.substring("额外 ".length()); ui.emphasize(extra, value, MONO_SEMIBOLD); ui.tintPart(extra, value, INK); }
            LayoutParams extraPos = new LayoutParams(-2, -2); extraPos.setMarginStart(ui.dp(8)); info.addView(extra, extraPos); ui.block(this, info, 6);
            View rule = new View(getContext()); rule.setBackgroundColor(LINE);
            LayoutParams rulePos = new LayoutParams(-1, ui.dp(1)); rulePos.topMargin = ui.dp(6); addView(rule, rulePos);
            LinearLayout invitation = ui.row(); String code = saved.inviteCode();
            TextView invite = ui.single(ui.meta("邀请码 " + (code.isEmpty() ? saved.inviteExhausted() ? "已满" : "待获取" : code), 9.5f, MUTED));
            invite.setMinHeight(ui.dp(22)); invite.setGravity(Gravity.CENTER_VERTICAL);
            if (!code.isEmpty()) {
                ui.emphasize(invite, code, MONO_MEDIUM);
                ui.tintPart(invite, code, INK);
                ui.touch(invite, Color.TRANSPARENT, 4, 0, () -> {
                    String latest = quotas.card(id).inviteCode(); if (latest.isEmpty()) return;
                    ClipboardManager clipboard = getContext().getSystemService(ClipboardManager.class); if (clipboard == null) return;
                    try { clipboard.setPrimaryClip(ClipData.newPlainText("Muse 邀请码", latest)); host.notice("已复制邀请码：" + latest); }
                    catch (RuntimeException unavailable) { host.notice("无法复制邀请码"); }
                });
                invite.setContentDescription("邀请码 " + code + "，点按复制");
            }
            LinearLayout codeRow = ui.nameRow(); codeRow.addView(invite, new LayoutParams(-2, -2));
            if (!code.isEmpty()) {
                View copy = ui.iconView(R.drawable.ic_copy, MUTED, 10);
                LayoutParams copyPosition = new LayoutParams(ui.dp(10), ui.dp(10)); copyPosition.setMarginStart(ui.dp(4));
                codeRow.addView(copy, copyPosition); copy.setOnClickListener(view -> invite.performClick());
                copy.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            }
            invitation.addView(codeRow, new LayoutParams(0, -2, 1));
            String countValue = AccountCardLabels.inviteCount(saved);
            TextView count = ui.single(ui.meta("邀请 " + countValue, 9.5f, MUTED)); count.setMaxWidth(ui.dp(100)); ui.tintPart(count, countValue, TEXT2);
            LayoutParams countPos = new LayoutParams(-2, -2); countPos.setMarginStart(ui.dp(8)); invitation.addView(count, countPos); ui.block(this, invitation, 6);
            setTooltipText((quota == null ? "待同步" : quota.weekly(now)) + AccountCardLabels.time(saved.observed("usage"))
                + "\n" + AccountCardLabels.extraSummary(saved) + "\n" + AccountCardLabels.inviteDetails(saved));
        }
        void quotaFrame(float fraction) {
            if (!active || !usable || quota == null || quota.used() == null || percentage == null) return;
            if (exhausted) {
                percentage.setText("用完"); percentage.setTextColor(MUTED);
                ring.setQuota(quota, usable); MobileUi.setTicks(ticks, quota.used(), true); return;
            }
            double value = quota.used() * fraction;
            percentage.setText(fraction >= 1f && exhausted ? "用完" : Math.round(value) + "%");
            percentage.setTextColor(quotaColor(value));
            ring.setProgress(value); MobileUi.setTicks(ticks, value, true);
        }
        void shake() {
            if (!ValueAnimator.areAnimatorsEnabled()) return;
            if (motion != null) motion.cancel();
            motion = ObjectAnimator.ofFloat(this, TRANSLATION_X, 0, -ui.dp(5), ui.dp(4), -ui.dp(3), ui.dp(2), 0); motion.setDuration(360); motion.start();
        }
        @Override protected void onDetachedFromWindow() {
            if (motion != null) motion.cancel(); setTranslationX(0); super.onDetachedFromWindow();
        }
    }
}
