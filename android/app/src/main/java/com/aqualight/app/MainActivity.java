package com.aqualight.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity {

    private static final int REQ_PERMISSIONS = 1001;
    private static final int REQ_ENABLE_BT = 1002;
    private static final String COLOR_TAB = "color_tab";

    private static final int PRIMARY_TEXT = 0xFF142D48;
    private static final int SECONDARY_TEXT = 0xFF42607D;
    private static final int MUTED_TEXT = 0xFF627C97;
    private static final int ACCENT = 0xFF0866C7;
    private static final int RED = 0xFFC4475F;
    private static final int GREEN = 0xFF23836E;
    private static final int BLUE = 0xFF236ED0;
    private static final int GLASS_EDGE = 0xC2FFFFFF;
    private static final int TRACK = 0x45355777;
    private static final int PRESS = 0x220866C7;

    private BLEController ble;
    private boolean updatingUi;
    private boolean connected;
    private boolean connecting;
    private boolean awaitingBluetoothSetup;
    private boolean gatewayStarting;
    private Boolean widgetPowerRequest;
    private boolean powerOn = true;
    private int brightness = 10;
    private int red = 200;
    private int green = 140;
    private int blue = 70;
    private int selectedScene = 6; // 1..11; 0 = manual
    private int onHour = 18, onMinute = 0;
    private int offHour = 23, offMinute = 0;

    private View rootView;
    private TextView statusPillText;
    private View statusPill;
    private ImageView statusPillIcon;
    private TextView actionLabel;
    private ImageView actionIcon;
    private View actionButton;
    private ImageView refreshButton;
    private FrameLayout refreshSlot;
    private ValueAnimator refreshAnimator;
    private float refreshProgress;
    private TextView onTimeText, offTimeText;
    private TextView clearTimerButton;
    private View controlPage, colorPage;
    private SwipePages pages;
    private TextView controlTab, colorTab;
    private boolean showingColorTab;
    private ColorWheelView colorWheel;
    private int displayedColor = Color.TRANSPARENT;
    private final TextView[] channelButtons = new TextView[3];
    private TextView brightnessNumber;
    private SeekBar brightnessSeek;
    private final List<SceneTile> sceneTiles = new ArrayList<>();

    private final BLEController.Listener bleListener = new BLEController.Listener() {
        @Override
        public void onStatus(String text, boolean isConnected, boolean isConnecting) {
            bleStatus(text, isConnected, isConnecting);
        }

        @Override
        public void onState(LampProtocol.State state) {
            applyState(state);
            applyWidgetPowerRequest();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();
        showingColorTab = savedInstanceState != null && savedInstanceState.getBoolean(COLOR_TAB);
        rootView = buildRoot();
        setContentView(rootView);
        applyInsets(rootView);
        ble = new BLEController(this, bleListener);
        bleStatus("未连接", false, false);
        if (savedInstanceState == null) readWidgetPowerRequest(getIntent());
        if (GatewayService.running) bleStatus("网关模式运行中，手动控制已暂停", false, false);
        else ensurePermissionsAndStart();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(COLOR_TAB, showingColorTab);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!readWidgetPowerRequest(intent)) return;
        if (GatewayService.running || gatewayStarting) {
            widgetPowerRequest = null;
            Toast.makeText(this, "请先停止网关模式，再使用手动控制", Toast.LENGTH_LONG).show();
            return;
        }
        if (connected) applyWidgetPowerRequest();
        else ensurePermissionsAndStart();
    }

    private boolean readWidgetPowerRequest(Intent intent) {
        widgetPowerRequest = LampWidgetProvider.requestedPower(this, intent);
        return widgetPowerRequest != null;
    }

    private void applyWidgetPowerRequest() {
        if (widgetPowerRequest == null) return;
        boolean requestedPower = widgetPowerRequest;
        widgetPowerRequest = null;
        if (requestedPower != powerOn) setLampPower(requestedPower);
    }

    @Override
    protected void onStop() {
        if (!awaitingBluetoothSetup) widgetPowerRequest = null;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (refreshAnimator != null) refreshAnimator.cancel();
        if (ble != null) ble.stop();
        super.onDestroy();
    }

    private void configureWindow() {
        Window window = getWindow();
        window.setStatusBarColor(getColor(R.color.panel_top));
        window.setNavigationBarColor(getColor(R.color.panel_bottom));
        int appearance = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) appearance |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        window.getDecorView().setSystemUiVisibility(appearance);
    }

    private void applyInsets(View root) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                view.setPadding(0, bars.top, 0, bars.bottom);
                return insets;
            });
        } else {
            root.setFitsSystemWindows(true);
        }
    }

    private void ensurePermissionsAndStart() {
        if (GatewayService.running || gatewayStarting) {
            Toast.makeText(this, "请先停止网关模式，再使用手动控制", Toast.LENGTH_LONG).show();
            return;
        }
        if (ble == null || connecting || awaitingBluetoothSetup) return;
        List<String> missing = BLEController.missingPermissions(this);
        if (!missing.isEmpty()) {
            awaitingBluetoothSetup = true;
            bleStatus("请授予蓝牙扫描所需权限", false, false);
            requestPermissions(missing.toArray(new String[0]), REQ_PERMISSIONS);
            return;
        }
        startBluetooth();
    }

    private void startBluetooth() {
        if (BluetoothAdapter.getDefaultAdapter() != null && !ble.isBluetoothEnabled()) {
            awaitingBluetoothSetup = true;
            bleStatus("请开启蓝牙", false, false);
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
            return;
        }
        ble.rescan();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSIONS) return;
        awaitingBluetoothSetup = false;
        if (!BLEController.missingPermissions(this).isEmpty()) {
            bleStatus("权限未授予，请在系统设置中开启", false, false);
            return;
        }
        startBluetooth();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_ENABLE_BT) return;
        awaitingBluetoothSetup = false;
        if (resultCode == RESULT_OK) ble.rescan();
        else bleStatus("蓝牙未开启，点击重新连接", false, false);
    }

    // MARK: - Root

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundResource(R.drawable.panel_background);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), 0, dp(16), 0);
        content.addView(buildNav(), wrapParams());
        content.addView(buildTabs(), wrapParams());

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.addView(buildTimerCard(), cardParams(8));
        controls.addView(buildBrightnessCard(), cardParams(8));
        controls.addView(buildSceneCard(), cardParams(8));
        controlPage = scrollPage(controls);
        colorPage = scrollPage(buildColorPage());
        pages = new SwipePages();
        pages.addView(controlPage, new FrameLayout.LayoutParams(-1, -1));
        pages.addView(colorPage, new FrameLayout.LayoutParams(-1, -1));
        content.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1f));
        content.addView(buildBottomBar(), wrapParams());
        selectTab(showingColorTab);
        root.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return root;
    }

    private ScrollView scrollPage(View content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content);
        return scroll;
    }

    private LinearLayout buildTabs() {
        LinearLayout tabs = new LinearLine(this);
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        tabs.setBackground(glass(18, 0x83FFFFFF, 0x40FFFFFF));
        controlTab = text("控制", 14, PRIMARY_TEXT, true);
        colorTab = text("自定义颜色", 14, PRIMARY_TEXT, true);
        for (TextView tab : new TextView[]{controlTab, colorTab}) {
            tab.setGravity(Gravity.CENTER);
            tab.setMinHeight(dp(44));
            tab.setFocusable(true);
            tab.setOnClickListener(v -> selectTab(v == colorTab));
            tabs.addView(tab, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        return tabs;
    }

    private void selectTab(boolean showColor) {
        if (pages != null && pages.getWidth() > 0) {
            pages.finishAnimation();
            if (showingColorTab != showColor) {
                pages.transitionTo(showColor);
                return;
            }
        }
        showingColorTab = showColor;
        controlPage.setVisibility(showColor ? View.GONE : View.VISIBLE);
        colorPage.setVisibility(showColor ? View.VISIBLE : View.GONE);
        updateTabs();
    }

    private void updateTabs() {
        for (TextView tab : new TextView[]{controlTab, colorTab}) {
            boolean selected = (tab == colorTab) == showingColorTab;
            tab.setSelected(selected);
            tab.setTextColor(selected ? ACCENT : SECONDARY_TEXT);
            tab.setBackground(pressFeedback(selected
                    ? glass(15, Color.WHITE, 0xD8EDF6FF)
                    : rounded(Color.TRANSPARENT, 15, 0, 0), PRESS));
        }
    }

    private final class SwipePages extends FrameLayout {
        private final int touchSlop = ViewConfiguration.get(MainActivity.this).getScaledTouchSlop();
        private final Rect sliderBounds = new Rect();
        private float startX, startY;
        private boolean canSwipe;
        private boolean dragging;
        private float pageOffset;
        private ValueAnimator transition;

        SwipePages() {
            super(MainActivity.this);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    finishAnimation();
                    startX = event.getX();
                    startY = event.getY();
                    canSwipe = !startedOnBrightnessSlider();
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    rejectVerticalDrag(event);
                    return canSwipe && isHorizontalDrag(event, touchSlop);
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    canSwipe = false;
                    break;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    return canSwipe;
                case MotionEvent.ACTION_MOVE:
                    rejectVerticalDrag(event);
                    if (canSwipe) {
                        dragging = true;
                        setPageOffset(event.getX() - startX);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    boolean towardOtherPage = showingColorTab == (event.getX() > startX);
                    if (canSwipe && towardOtherPage
                            && isHorizontalDrag(event, Math.max(dp(44), touchSlop * 2))) {
                        transitionTo(!showingColorTab);
                    } else if (dragging) {
                        animatePages(0, showingColorTab);
                    }
                    canSwipe = false;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) animatePages(0, showingColorTab);
                    canSwipe = false;
                    break;
            }
            return true;
        }

        void transitionTo(boolean showColor) {
            if (showColor == showingColorTab) return;
            animatePages(showColor ? -getWidth() : getWidth(), showColor);
        }

        private void setPageOffset(float offset) {
            int width = getWidth();
            pageOffset = showingColorTab ? Math.max(0, Math.min(offset, width))
                    : Math.min(0, Math.max(offset, -width));
            controlPage.setVisibility(View.VISIBLE);
            colorPage.setVisibility(View.VISIBLE);
            controlPage.setTranslationX(showingColorTab ? pageOffset - width : pageOffset);
            colorPage.setTranslationX(showingColorTab ? pageOffset : pageOffset + width);
        }

        private void animatePages(float target, boolean destination) {
            if (transition != null) transition.cancel();
            transition = ValueAnimator.ofFloat(pageOffset, target);
            transition.setDuration(Math.max(100, Math.round(250 * Math.abs(target - pageOffset) / getWidth())));
            transition.addUpdateListener(animation -> setPageOffset((float) animation.getAnimatedValue()));
            transition.addListener(new android.animation.AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override
                public void onAnimationCancel(android.animation.Animator animation) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    if (cancelled) return;
                    transition = null;
                    showingColorTab = destination;
                    pageOffset = 0;
                    controlPage.setTranslationX(0);
                    colorPage.setTranslationX(0);
                    controlPage.setVisibility(destination ? View.GONE : View.VISIBLE);
                    colorPage.setVisibility(destination ? View.VISIBLE : View.GONE);
                    updateTabs();
                }
            });
            transition.start();
        }

        private void finishAnimation() {
            if (transition != null) transition.end();
        }

        private boolean startedOnBrightnessSlider() {
            if (showingColorTab || !brightnessSeek.isEnabled()) return false;
            sliderBounds.set(0, 0, brightnessSeek.getWidth(), brightnessSeek.getHeight());
            offsetDescendantRectToMyCoords(brightnessSeek, sliderBounds);
            return sliderBounds.contains((int) startX, (int) startY);
        }

        private void rejectVerticalDrag(MotionEvent event) {
            float vertical = Math.abs(event.getY() - startY);
            if (vertical > touchSlop && vertical >= Math.abs(event.getX() - startX)) {
                canSwipe = false;
            }
        }

        private boolean isHorizontalDrag(MotionEvent event, int distance) {
            float horizontal = Math.abs(event.getX() - startX);
            return horizontal >= distance
                    && horizontal > 1.3f * Math.abs(event.getY() - startY);
        }
    }

    private View buildNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER);
        nav.setPadding(0, dp(5), 0, dp(8));

        statusPill = new LinearLayout(this);
        LinearLayout pill = (LinearLayout) statusPill;
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(12), dp(7), dp(12), dp(7));
        statusPillIcon = new ImageView(this);
        statusPillIcon.setImageResource(R.drawable.ic_link);
        statusPillIcon.setImageTintList(ColorStateList.valueOf(SECONDARY_TEXT));
        pill.addView(statusPillIcon, sizeParams(15, 15));
        statusPillText = text("未连接", 12, SECONDARY_TEXT, true);
        statusPillText.setSingleLine(true);
        statusPillText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusPillText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams tlp = contentParams();
        tlp.leftMargin = dp(5);
        pill.addView(statusPillText, tlp);
        LinearLayout pillHolder = new LinearLayout(this);
        pillHolder.setGravity(Gravity.CENTER);
        pillHolder.addView(pill, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)));
        nav.addView(pillHolder, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(32)));
        return nav;
    }

    private LinearLayout buildTimerCard() {
        LinearLayout card = card();
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(sectionTitle(R.drawable.ic_timer, "定时"), contentParams());
        line.addView(spacer(), new LinearLayout.LayoutParams(0, 1, 1f));
        clearTimerButton = text("清除时间", 12, ACCENT, true);
        clearTimerButton.setGravity(Gravity.CENTER);
        clearTimerButton.setMinHeight(dp(40));
        clearTimerButton.setPadding(dp(12), 0, dp(12), 0);
        clearTimerButton.setBackground(pressFeedback(glass(12, 0xB8FFFFFF, 0x60FFFFFF), PRESS));
        clearTimerButton.setFocusable(true);
        clearTimerButton.setOnClickListener(v -> {
            if (connected && ble != null) ble.setTimerOff();
        });
        line.addView(clearTimerButton, contentParams());
        card.addView(line, wrapParams());

        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.HORIZONTAL);
        fields.setGravity(Gravity.CENTER_VERTICAL);
        fields.setPadding(0, dp(8), 0, 0);
        onTimeText = timePill("开灯 18:00", true);
        fields.addView(onTimeText, new LinearLayout.LayoutParams(0, dp(36), 1f));
        TextView arrow = text("→", 13, MUTED_TEXT, false);
        arrow.setGravity(Gravity.CENTER);
        fields.addView(arrow, sizeParams(22, 36));
        offTimeText = timePill("关灯 23:00", false);
        fields.addView(offTimeText, new LinearLayout.LayoutParams(0, dp(36), 1f));
        card.addView(fields, wrapParams());
        return card;
    }

    private TextView timePill(String label, final boolean isOn) {
        TextView t = text(label, 12, SECONDARY_TEXT, true);
        t.setBackground(pressFeedback(glass(11, 0xADFFFFFF, 0x52FFFFFF), PRESS));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(4), dp(7), dp(4), dp(7));
        t.setClickable(true);
        t.setOnClickListener(v -> pickTime(isOn));
        return t;
    }

    private void pickTime(final boolean on) {
        if (!connected) return;
        int h = on ? onHour : offHour;
        int m = on ? onMinute : offMinute;
        new TimePickerDialog(this, (view, hh, mm) -> {
            if (on) {
                onHour = hh; onMinute = mm;
                onTimeText.setText("开灯 " + LampProtocol.timeString(hh, mm));
            } else {
                offHour = hh; offMinute = mm;
                offTimeText.setText("关灯 " + LampProtocol.timeString(hh, mm));
            }
            if (connected && ble != null) ble.setTimer(onHour, onMinute, offHour, offMinute);
        }, h, m, true).show();
    }

    private LinearLayout buildColorPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_VERTICAL);

        colorWheel = new ColorWheelView(this);
        colorWheel.setContentDescription("颜色圆盘");
        colorWheel.setListener((rgb, committed) -> {
            int deviceRgb = Color.rgb(
                    Math.round(Color.red(rgb) * 200f / 255f),
                    Math.round(Color.green(rgb) * 200f / 255f),
                    Math.round(Color.blue(rgb) * 200f / 255f));
            if (committed) applyManualColor(deviceRgb);
            else updateColorReadout(deviceRgb);
        });
        page.addView(colorWheel, wrapParams());

        LinearLayout channels = new LinearLine(this);
        int[] accents = {RED, GREEN, BLUE};
        for (int i = 0; i < channelButtons.length; i++) {
            final int channel = i;
            TextView button = text("", 13, accents[i], true);
            button.setGravity(Gravity.CENTER);
            button.setMinHeight(dp(48));
            button.setFocusable(true);
            button.setBackground(pressFeedback(rounded(Color.TRANSPARENT, 13, 0, 0), PRESS));
            button.setOnClickListener(v -> showColorDialog(channel, accents[channel]));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) params.setMarginStart(dp(7));
            channels.addView(button, params);
            channelButtons[i] = button;
        }
        page.addView(channels, cardParams(7));
        updateColor();
        return page;
    }

    private void updateColor() {
        int rgb = Color.rgb(red, green, blue);
        colorWheel.setColor(Color.rgb(
                Math.min(255, Math.round(red * 255f / 200f)),
                Math.min(255, Math.round(green * 255f / 200f)),
                Math.min(255, Math.round(blue * 255f / 200f))));
        if (!colorWheel.isSelecting()) updateColorReadout(rgb);
    }

    private void updateColorReadout(int rgb) {
        if (rgb == displayedColor) return;
        displayedColor = rgb;
        int[] channels = {Color.red(rgb), Color.green(rgb), Color.blue(rgb)};
        String[] names = {"红色", "绿色", "蓝色"};
        for (int i = 0; i < channelButtons.length; i++) {
            channelButtons[i].setText("RGB".charAt(i) + "  " + channels[i]);
            channelButtons[i].setContentDescription("调整" + names[i] + "，当前 " + channels[i]);
        }
    }

    private void applyManualColor(int rgb) {
        if (!connected || ble == null) return;
        red = Color.red(rgb);
        green = Color.green(rgb);
        blue = Color.blue(rgb);
        updateColor();
        rememberManualColor();
        selectedScene = 0;
        updateSceneTiles();
        ble.setRGB(red, green, blue);
    }

    private void showColorDialog(int channel, int color) {
        if (!connected || ble == null) return;
        int original = channel == 0 ? red : channel == 1 ? green : blue;
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setPadding(dp(20), dp(8), dp(20), dp(12));
        TextView hint = text("拖动圆环调整，范围 0–255", 13, SECONDARY_TEXT, false);
        hint.setGravity(Gravity.CENTER);
        content.addView(hint, wrapParams());
        RgbDialView editor = new RgbDialView(this);
        editor.setChannelColor(color);
        editor.setValue(original);
        editor.setContentDescription("拖动调整颜色数值");
        editor.setListener(value -> {});
        LinearLayout.LayoutParams dialParams = sizeParams(220, 220);
        dialParams.topMargin = dp(12);
        content.addView(editor, dialParams);
        new AlertDialog.Builder(this)
                .setTitle(new String[]{"调整红色", "调整绿色", "调整蓝色"}[channel])
                .setView(content)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (dialog, which) -> {
                    if (!connected || ble == null) return;
                    int value = editor.getValue();
                    if (value == original) return;
                    applyManualColor(Color.rgb(channel == 0 ? value : red,
                            channel == 1 ? value : green, channel == 2 ? value : blue));
                }).show();
    }

    private void rememberManualColor() {
        getPreferences(MODE_PRIVATE).edit().putBoolean("manual", true)
                .putInt("manual_rgb", (red << 16) | (green << 8) | blue).apply();
    }

    private LinearLayout buildSceneCard() {
        LinearLayout card = card();
        card.addView(sectionTitle(R.drawable.ic_grid, "场景模式"), wrapParams());

        int index = 0;
        for (int r = 0; r < 3; r++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 4; c++) {
                if (index < 12) {
                    int current = index;
                    SceneTile tile = new SceneTile(current + 1);
                    LinearLayout.LayoutParams tileParams = new LinearLayout.LayoutParams(0, dp(78), 1f);
                    if (c > 0) tileParams.leftMargin = dp(4);
                    line.addView(tile, tileParams);
                    sceneTiles.add(tile);
                    index++;
                } else {
                    LinearLayout.LayoutParams emptyParams = new LinearLayout.LayoutParams(0, dp(72), 1f);
                    if (c > 0) emptyParams.leftMargin = dp(4);
                    line.addView(spacer(), emptyParams);
                }
            }
            LinearLayout.LayoutParams lineParams = wrapParams();
            if (r == 0) lineParams.topMargin = dp(10);
            card.addView(line, lineParams);
            if (r < 2) {
                View gap = new View(this);
                card.addView(gap, sizeParams(1, 4));
            }
        }
        return card;
    }

    private LinearLayout buildBrightnessCard() {
        LinearLayout card = card();
        LinearLine title = new LinearLine(this);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(sectionTitle(R.drawable.ic_sun, "亮度"), contentParams());
        title.addView(spacer(), new LinearLayout.LayoutParams(0, 1, 1f));
        brightnessNumber = text("10", 18, PRIMARY_TEXT, true);
        title.addView(brightnessNumber, contentParams());
        title.addView(text("档", 12, SECONDARY_TEXT, false), contentParams());
        card.addView(title, wrapParams());

        brightnessSeek = new SeekBar(this);
        brightnessSeek.setMax(9);
        brightnessSeek.setProgress(brightness - 1);
        brightnessSeek.setSplitTrack(false);
        brightnessSeek.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        brightnessSeek.setProgressBackgroundTintList(ColorStateList.valueOf(TRACK));
        brightnessSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || updatingUi) return;
                brightness = progress + 1;
                brightnessNumber.setText(String.valueOf(brightness));
                setBrightnessTint();
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (!updatingUi && connected && ble != null) ble.setBrightness(brightness);
            }
        });
        LinearLayout.LayoutParams bp = wrapParams();
        bp.topMargin = dp(8);
        card.addView(brightnessSeek, bp);
        setBrightnessTint();
        return card;
    }

    private void setBrightnessTint() {
        int tint = connected ? ACCENT : 0xFF91AAC5;
        brightnessSeek.setProgressTintList(ColorStateList.valueOf(tint));
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLine(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(8), 0, dp(10));

        refreshButton = iconButton(R.drawable.ic_refresh, "刷新状态", () -> {
            if (connected) ble.refreshStatus();
        });
        refreshSlot = new FrameLayout(this);
        refreshSlot.addView(refreshButton, new FrameLayout.LayoutParams(
                dp(43), dp(43), Gravity.LEFT | Gravity.CENTER_VERTICAL));
        bar.addView(refreshSlot, sizeParams(0, 43));

        actionButton = new LinearLine(this);
        LinearLayout action = (LinearLayout) actionButton;
        action.setGravity(Gravity.CENTER);
        actionIcon = new ImageView(this);
        actionIcon.setImageResource(R.drawable.ic_power);
        actionIcon.setImageTintList(ColorStateList.valueOf(ACCENT));
        action.addView(actionIcon, sizeParams(19, 19));
        actionLabel = text("关闭灯光", 15, ACCENT, true);
        LinearLayout.LayoutParams alp = contentParams();
        alp.leftMargin = dp(9);
        action.addView(actionLabel, alp);
        action.setClickable(true);
        action.setOnClickListener(v -> onPrimaryAction());
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, dp(49), 1f);
        ap.rightMargin = dp(9);
        bar.addView(action, ap);
        setRefreshProgress(0f);

        bar.addView(iconButton(R.drawable.ic_more, "更多", this::showMoreDialog), sizeParams(43, 43));
        return bar;
    }

    private void animateRefreshButton(boolean show) {
        if (refreshAnimator != null) refreshAnimator.cancel();
        refreshButton.setEnabled(show);
        refreshButton.setImportantForAccessibility(show
                ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        float target = show ? 1f : 0f;
        if (!actionButton.isLaidOut() || refreshProgress == target) {
            setRefreshProgress(target);
            return;
        }
        refreshAnimator = ValueAnimator.ofFloat(refreshProgress, target);
        refreshAnimator.setDuration(220);
        refreshAnimator.addUpdateListener(animation ->
                setRefreshProgress((float) animation.getAnimatedValue()));
        refreshAnimator.start();
    }

    private void setRefreshProgress(float progress) {
        refreshProgress = progress;
        refreshSlot.setVisibility(progress > 0f ? View.VISIBLE : View.GONE);
        int width = Math.round((dp(43) + dp(9)) * progress);
        if (refreshSlot.getLayoutParams().width != width) {
            refreshSlot.getLayoutParams().width = width;
            refreshSlot.requestLayout();
        }
        refreshButton.setTranslationX(dp(43) * (progress - 1f) / 2f);
        refreshButton.setScaleX(progress);
        refreshButton.setScaleY(progress);
        refreshButton.setAlpha(progress);
    }

    private void onPrimaryAction() {
        if (!connected) {
            ensurePermissionsAndStart();
            return;
        }
        setLampPower(!powerOn);
    }

    private void setLampPower(boolean on) {
        actionButton.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        ble.setPower(on);
    }

    // MARK: - State sync

    private void applyState(LampProtocol.State state) {
        updatingUi = true;
        powerOn = state.power;
        brightness = Math.max(1, Math.min(10, state.brightness));
        red = state.red; green = state.green; blue = state.blue;
        int rgb = (red << 16) | (green << 8) | blue;
        boolean manual = getPreferences(MODE_PRIVATE).getBoolean("manual", false)
                && getPreferences(MODE_PRIVATE).getInt("manual_rgb", -1) == rgb;
        selectedScene = manual ? 0 : state.scene >= 1 && state.scene <= 11 ? state.scene : 0;
        onHour = state.onHour; onMinute = state.onMinute;
        offHour = state.offHour; offMinute = state.offMinute;

        updateColor();
        brightnessNumber.setText(String.valueOf(brightness));
        brightnessSeek.setProgress(brightness - 1);
        setBrightnessTint();
        onTimeText.setText("开灯 " + LampProtocol.timeString(onHour, onMinute));
        offTimeText.setText("关灯 " + LampProtocol.timeString(offHour, offMinute));
        updateSceneTiles();
        updatePrimaryAction();
        updatingUi = false;
    }

    private void updateSceneTiles() {
        for (SceneTile tile : sceneTiles) {
            tile.setChosen(tile.sceneIndex == (selectedScene == 0 ? 12 : selectedScene));
        }
    }

    private void updatePrimaryAction() {
        if (actionLabel == null) return;
        actionLabel.setText(connected ? (powerOn ? "关闭灯光" : "打开灯光")
                : connecting ? "连接中…" : "重新连接");
        actionIcon.setImageResource(connected ? R.drawable.ic_power : R.drawable.ic_bluetooth);
        boolean highlighted = connected ? powerOn : !connecting;
        int tint = highlighted ? ACCENT : SECONDARY_TEXT;
        actionLabel.setTextColor(tint);
        actionIcon.setImageTintList(ColorStateList.valueOf(tint));
        if (actionButton.getBackground() == null || actionButton.isActivated() != highlighted) {
            actionButton.setActivated(highlighted);
            actionButton.setBackground(pressFeedback(highlighted
                    ? glass(100, Color.WHITE, 0xDDF4FAFF)
                    : glass(100, 0xBFFFFFFF, 0x66FFFFFF), PRESS));
        }
    }

    private void bleStatus(String message, boolean isConnected, boolean isConnecting) {
        connecting = isConnecting;
        if (!isConnected && !isConnecting && !awaitingBluetoothSetup) widgetPowerRequest = null;
        statusPillText.setText(message);
        if (connected == isConnected && actionButton.getBackground() != null) {
            updatePrimaryAction();
            return;
        }
        connected = isConnected;
        animateRefreshButton(isConnected);
        if (isConnected) {
            int feedback = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY;
            rootView.performHapticFeedback(feedback);
        }
        int statusTint = isConnected ? ACCENT : SECONDARY_TEXT;
        statusPillIcon.setImageResource(isConnected ? R.drawable.ic_link : R.drawable.ic_wifi_off);
        statusPillIcon.setImageTintList(ColorStateList.valueOf(statusTint));
        statusPillText.setTextColor(statusTint);
        statusPill.setBackground(isConnected ? glass(100, 0xF0FFFFFF, 0xB0FFFFFF)
                : glass(100, 0x9AFFFFFF, 0x65FFFFFF));
        setBrightnessTint();
        colorWheel.setEnabled(isConnected);
        for (TextView button : channelButtons) button.setEnabled(isConnected);
        brightnessSeek.setEnabled(isConnected);
        onTimeText.setEnabled(isConnected);
        offTimeText.setEnabled(isConnected);
        clearTimerButton.setEnabled(isConnected);
        clearTimerButton.setAlpha(isConnected ? 1f : 0.55f);
        for (SceneTile tile : sceneTiles) tile.setEnabledControl(isConnected);
        updatePrimaryAction();
    }

    // MARK: - Dialogs

    private void showMoreDialog() {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle("设备操作");
        dialog.setCanceledOnTouchOutside(true);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(16), dp(20), dp(16), dp(12));

        TextView title = text("设备操作", 22, PRIMARY_TEXT, true);
        title.setPadding(dp(4), 0, dp(4), 0);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) title.setAccessibilityHeading(true);
        sheet.addView(title, wrapParams());
        sheet.addView(deviceAction(R.drawable.ic_link, "HA 网关模式", "保持蓝牙长连接，接收 HA 和桌面指令",
                0xFF135CBD, 0xFFE5F0FF, dialog, this::showGatewayDialog), cardParams(16));
        sheet.addView(deviceAction(R.drawable.ic_refresh, "重新扫描", "查找附近的水族灯",
                0xFF135CBD, 0xFFE5F0FF, dialog, this::ensurePermissionsAndStart), cardParams(16));
        sheet.addView(deviceAction(R.drawable.ic_wifi_off, "断开连接", "结束当前蓝牙连接或扫描",
                0xFFAD343B, 0xFFFFEBED, dialog, () -> ble.disconnect()), cardParams(8));
        sheet.addView(deviceAction(R.drawable.ic_sliders, "自定义帧", "向已连接的灯发送十六进制指令",
                SECONDARY_TEXT, 0xFFE8EEF7, dialog, this::showCustomFrameDialog), cardParams(8));

        TextView close = text("关闭", 14, SECONDARY_TEXT, true);
        close.setGravity(Gravity.CENTER);
        close.setMinHeight(dp(48));
        close.setBackground(pressFeedback(glass(14, 0xCFFFFFFF, 0x92FFFFFF), PRESS));
        close.setFocusable(true);
        close.setOnClickListener(v -> dialog.dismiss());
        sheet.addView(close, cardParams(16));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(glass(28, 0xFFF0F7FF, 0xFFC9DDF1));
        scroll.setClipToOutline(true);
        scroll.addView(sheet);
        dialog.setContentView(scroll);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(0.36f);
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        WindowManager.LayoutParams attributes = window.getAttributes();
        attributes.y = dp(12);
        window.setAttributes(attributes);
        dialog.show();
        window.setLayout(Math.min(rootView.getWidth() - dp(32), dp(440)),
                WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private void showGatewayDialog() {
        android.content.SharedPreferences prefs = getSharedPreferences(GatewayService.PREFS, MODE_PRIVATE);
        String address = prefs.getString(GatewayService.ADDRESS, "未选择");
        String token = prefs.getString(GatewayService.TOKEN, "");
        if (token.isEmpty()) {
            byte[] random = new byte[32];
            new java.security.SecureRandom().nextBytes(random);
            StringBuilder result = new StringBuilder();
            for (byte b : random) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            token = result.toString();
            prefs.edit().putString(GatewayService.TOKEN, token).apply();
        }
        final String credential = token;
        String[] actions = GatewayService.running
                ? new String[]{"停止网关", "复制令牌"}
                : new String[]{"选择当前连接的 LBY003", "开启网关", "复制令牌"};
        new AlertDialog.Builder(this).setTitle("HA 网关模式\n" + (GatewayService.running ? "运行中" : "已停止")
                + " · 目标：" + address + " · 端口：" + GatewayService.PORT)
                .setItems(actions, (dialog, which) -> {
                    if (GatewayService.running && which == 0) {
                        stopService(new Intent(this, GatewayService.class));
                        gatewayStarting = false;
                        bleStatus("网关已停止，可重新连接", false, false);
                    } else if ((!GatewayService.running && which == 2) || (GatewayService.running && which == 1)) {
                        android.content.ClipboardManager clipboard = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("AquaLight token", credential));
                        Toast.makeText(this, "令牌已复制", Toast.LENGTH_SHORT).show();
                    } else if (which == 0) {
                        String name = ble.currentName();
                        String selected = ble.currentAddress();
                        if (selected == null || name == null || !name.equalsIgnoreCase("LBY003")) {
                            Toast.makeText(this, "请先连接名称为 LBY003 的目标灯", Toast.LENGTH_LONG).show();
                        } else {
                            prefs.edit().putString(GatewayService.ADDRESS, selected).apply();
                            Toast.makeText(this, "已选择当前 LBY003", Toast.LENGTH_SHORT).show();
                        }
                    } else {
                        if ("未选择".equals(address) || !BLEController.missingPermissions(this).isEmpty() || !ble.isBluetoothEnabled()) {
                            Toast.makeText(this, "请选择目标并开启蓝牙、授予权限", Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (Build.VERSION.SDK_INT >= 29 && Build.VERSION.SDK_INT <= 30
                                && checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            new AlertDialog.Builder(this).setTitle("允许后台蓝牙扫描")
                                    .setMessage("Android 10/11 锁屏后发现灯需要定位权限设为始终允许。应用仅使用该权限扫描蓝牙设备。请在应用权限设置中修改后重新开启网关。")
                                    .setPositiveButton("打开设置", (d, w) -> startActivity(new Intent(
                                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            android.net.Uri.parse("package:" + getPackageName()))))
                                    .setNegativeButton("取消", null).show();
                            return;
                        }
                        gatewayStarting = true;
                        ble.disconnect();
                        bleStatus("网关模式运行中，手动控制已暂停", false, false);
                        Intent service = new Intent(this, GatewayService.class);
                        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service); else startService(service);
                        gatewayStarting = false;
                        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1003);
                        }
                    }
                }).setNegativeButton("关闭", null).show();
    }

    private View deviceAction(int iconRes, String title, String detail, int tint, int iconBackground,
                              Dialog dialog, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(pressFeedback(glass(18, 0xEDFFFFFF, 0x96FFFFFF), PRESS));
        row.setContentDescription(title + "，" + detail);
        row.setFocusable(true);
        row.setOnClickListener(v -> {
            dialog.dismiss();
            action.run();
        });

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(tint));
        icon.setBackground(rounded(iconBackground, 13, 0, 0));
        icon.setPadding(dp(10), dp(10), dp(10), dp(10));
        row.addView(icon, sizeParams(40, 40));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        TextView name = text(title, 15, tint, true);
        labels.addView(name, wrapParams());
        TextView description = text(detail, 12, SECONDARY_TEXT, false);
        labels.addView(description, cardParams(5));
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        labelParams.setMarginStart(dp(12));
        labelParams.setMarginEnd(dp(8));
        row.addView(labels, labelParams);

        ImageView chevron = new ImageView(this);
        chevron.setImageResource(R.drawable.ic_chevron_right);
        chevron.setImageTintList(ColorStateList.valueOf(SECONDARY_TEXT));
        row.addView(chevron, sizeParams(16, 16));
        return row;
    }

    private void showCustomFrameDialog() {
        if (!connected) {
            Toast.makeText(this, "请先连接水族灯", Toast.LENGTH_SHORT).show();
            return;
        }
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("FE 01 00 04 32 03 D1 05");
        input.setTypeface(Typeface.MONOSPACE);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        int p = dp(16);
        input.setPadding(p, p, p, p);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("自定义帧").setView(input)
                .setNegativeButton("取消", null).setPositiveButton("发送", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String value = input.getText().toString();
                    if (LampProtocol.parseHex(value) == null) {
                        Toast.makeText(this, "格式无效", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!connected) {
                        Toast.makeText(this, "连接已断开，请重新连接", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    ble.sendCustom(value);
                    dialog.dismiss();
                }));
        dialog.show();
    }

    // MARK: - Builders

    private LinearLayout card() {
        LinearLayout card = new LinearLine(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(9), dp(14), dp(9));
        card.setBackground(glass(19, 0x94FFFFFF, 0x55FFFFFF));
        return card;
    }

    private LinearLayout sectionTitle(int iconRes, String label) {
        LinearLayout title = new LinearLine(this);
        title.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(PRIMARY_TEXT));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        title.addView(icon, sizeParams(20, 20));
        TextView tv = text(label, 14, PRIMARY_TEXT, true);
        LinearLayout.LayoutParams labelParams = contentParams();
        labelParams.leftMargin = dp(8);
        title.addView(tv, labelParams);
        return title;
    }

    private RippleDrawable pressFeedback(GradientDrawable background, int color) {
        return new RippleDrawable(ColorStateList.valueOf(color), background, null);
    }

    private ImageView iconButton(int res, String desc, Runnable action) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setImageTintList(ColorStateList.valueOf(SECONDARY_TEXT));
        iv.setBackground(pressFeedback(glass(100, 0xC9FFFFFF, 0x6BFFFFFF), PRESS));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setClickable(true);
        iv.setContentDescription(desc);
        iv.setOnClickListener(v -> action.run());
        return iv;
    }

    private TextView text(String value, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(bold ? Typeface.create("sans-serif-medium", Typeface.NORMAL)
                : Typeface.create("sans-serif", Typeface.NORMAL));
        tv.setIncludeFontPadding(false);
        return tv;
    }

    private GradientDrawable rounded(int color, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeColor);
        return d;
    }

    private GradientDrawable circle(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private GradientDrawable glass(int radiusDp, int start, int end) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{start, end});
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), GLASS_EDGE);
        return d;
    }

    private View spacer() {
        return new View(this);
    }

    private LinearLayout.LayoutParams wrapParams() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams contentParams() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams cardParams(int topDp) {
        LinearLayout.LayoutParams lp = wrapParams();
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams sizeParams(int w, int h) {
        return new LinearLayout.LayoutParams(dp(w), dp(h));
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    // MARK: - Scene tile

    private final class SceneTile extends FrameLayout {
        final int sceneIndex;
        final TextView label;
        final LinearLayout body;

        SceneTile(int sceneIndex) {
            super(MainActivity.this);
            this.sceneIndex = sceneIndex;
            setClickable(true);
            setFocusable(true);

            body = new LinearLayout(getContext());
            body.setOrientation(LinearLayout.VERTICAL);
            body.setGravity(Gravity.CENTER);
            body.setPadding(dp(2), dp(4), dp(2), dp(4));
            ImageView image = new ImageView(getContext());
            if (sceneIndex <= LampProtocol.SCENE_RGB.length) {
                image.setBackground(circle(0xFF000000 | LampProtocol.SCENE_RGB[sceneIndex - 1]));
            } else {
                image.setImageResource(R.drawable.scene_manual);
            }
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            body.addView(image, sizeParams(34, 34));
            String name = sceneIndex >= 1 && sceneIndex <= 11
                    ? LampProtocol.SCENE_NAMES[sceneIndex - 1] : "手动";
            label = text(name, 13, PRIMARY_TEXT, true);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams labelParams = wrapParams();
            labelParams.topMargin = dp(5);
            body.addView(label, labelParams);
            addView(body, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            setChosen(false);

            setOnClickListener(v -> {
                if (!connected || ble == null) return;
                if (sceneIndex == 12) {
                    rememberManualColor();
                    selectedScene = 0;
                    updateSceneTiles();
                    selectTab(true);
                } else {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("manual", false).apply();
                    selectedScene = sceneIndex;
                    updateSceneTiles();
                    ble.setScene(sceneIndex);
                }
            });
        }

        void setChosen(boolean sel) {
            setSelected(sel);
            setBackground(pressFeedback(sel
                    ? rounded(0xFFE1F0FF, 13, ACCENT, 2)
                    : glass(13, 0x83FFFFFF, 0x40FFFFFF), PRESS));
            label.setTextColor(sel ? ACCENT : PRIMARY_TEXT);
        }

        void setEnabledControl(boolean on) {
            setEnabled(on);
            setAlpha(on ? 1f : 0.72f);
        }
    }

    private static class LinearLine extends LinearLayout {
        LinearLine(Activity a) {
            super(a);
            setOrientation(LinearLayout.HORIZONTAL);
        }
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onProgressChanged(SeekBar s, int p, boolean f) {}
        @Override public void onStartTrackingTouch(SeekBar s) {}
        @Override public void onStopTrackingTouch(SeekBar s) {}
    }
}
