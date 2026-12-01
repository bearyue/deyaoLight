package com.aqualight.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Aquarium Glow V2 - 三圆环版.
 * Layout strictly follows Design/aquarium_rgb_v2: nav -> timer -> color(3 dials) -> scenes(5 cols) -> brightness -> bottom bar.
 * Online = warm background + blue accents, offline = cool background + muted controls.
 * BLE control uses the verified protocol (LampProtocol / BLEController).
 */
public final class MainActivity extends Activity {

    private static final int REQ_PERMISSIONS = 1001;
    private static final int REQ_ENABLE_BT = 1002;

    private static final int PRIMARY_TEXT = 0xFF17253A;
    private static final int SECONDARY_TEXT = 0xFF52647D;
    private static final int MUTED_TEXT = 0xFF8492A8;
    private static final int CONNECTED = 0xFF15B96C;
    private static final int RED = 0xFFFF3856;
    private static final int GREEN = 0xFF00B83D;
    private static final int BLUE = 0xFF0878FF;
    private static final int CARD_BG = 0xA8FFFFFF;
    private static final int CARD_STROKE = 0xE0FFFFFF;

    private BLEController ble;
    private boolean updatingUi;
    private boolean connected;
    private boolean powerOn = true;
    private boolean timerEnabled;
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
    private Switch timerSwitch;
    private TextView onTimeText, offTimeText;
    private RgbDialView dialR, dialG, dialB;
    private TextView brightnessNumber;
    private SeekBar brightnessSeek;
    private final List<SceneTile> sceneTiles = new ArrayList<>();

    private final BLEController.Listener bleListener = new BLEController.Listener() {
        @Override
        public void onStatus(String text, boolean isConnected) {
            runOnUiThread(() -> bleStatus(isConnected));
        }

        @Override
        public void onState(LampProtocol.State state) {
            runOnUiThread(() -> applyState(state));
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();
        rootView = buildRoot();
        setContentView(rootView);
        applyInsets(rootView);
        ble = new BLEController(this, bleListener);
        bleStatus(false);
        ensurePermissionsAndStart();
    }

    @Override
    protected void onDestroy() {
        if (ble != null) ble.stop();
        super.onDestroy();
    }

    private void configureWindow() {
        Window window = getWindow();
        window.setStatusBarColor(Color.WHITE);
        window.setNavigationBarColor(Color.WHITE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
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
        List<String> missing = BLEController.missingPermissions(this);
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMISSIONS);
            return;
        }
        startBluetooth();
    }

    private void startBluetooth() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return;
        if (!adapter.isEnabled()) {
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
            return;
        }
        ble.start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSIONS) return;
        for (int result : grantResults) {
            if (result != PackageManager.PERMISSION_GRANTED) return;
        }
        startBluetooth();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT && resultCode == RESULT_OK && ble != null) ble.start();
    }

    // MARK: - Root

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        root.setBackground(getResources().getDrawable(R.drawable.bg_offline));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), 0, dp(16), 0);
        content.addView(buildNav(), wrapParams());
        content.addView(buildTimerCard(), cardParams(0));
        content.addView(buildColorCard(), cardParams(8));
        content.addView(buildBrightnessCard(), cardParams(8));
        LinearLayout.LayoutParams sceneParams = cardParams(8);
        sceneParams.weight = 1f;
        content.addView(buildSceneCard(), sceneParams);
        content.addView(buildBottomBar(), wrapParams());
        root.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return root;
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
        statusPillIcon.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        pill.addView(statusPillIcon, sizeParams(15, 15));
        statusPillText = text("未连接", 12, Color.WHITE, true);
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

        timerSwitch = new Switch(this);
        timerSwitch.setShowText(false);
        timerSwitch.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        timerSwitch.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{CONNECTED, 0xFFC6D3E2}));
        timerSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (updatingUi || !connected || ble == null) return;
            if (checked) ble.setTimer(onHour, onMinute, offHour, offMinute);
            else ble.setTimerOff();
        });
        line.addView(timerSwitch, sizeParams(40, 24));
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
        t.setBackground(rounded(0xB0DCE7F4, 11, 0, 0));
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
            if (timerEnabled && ble != null) ble.setTimer(onHour, onMinute, offHour, offMinute);
        }, h, m, true).show();
    }

    private LinearLayout buildColorCard() {
        LinearLayout card = card();
        card.addView(sectionTitle(R.drawable.ic_droplet, "颜色"), wrapParams());

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, 0);
        dialR = dial(RED, 0);
        dialG = dial(GREEN, 1);
        dialB = dial(BLUE, 2);
        row.addView(dialWrap(dialR), new LinearLayout.LayoutParams(0, dp(64), 1f));
        row.addView(dialWrap(dialG), new LinearLayout.LayoutParams(0, dp(64), 1f));
        row.addView(dialWrap(dialB), new LinearLayout.LayoutParams(0, dp(64), 1f));
        card.addView(row, wrapParams());
        return card;
    }

    private LinearLayout dialWrap(RgbDialView dial) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setGravity(Gravity.CENTER);
        wrap.addView(dial, new LinearLayout.LayoutParams(dp(64), dp(64)));
        return wrap;
    }

    private RgbDialView dial(int color, final int channel) {
        RgbDialView d = new RgbDialView(this);
        d.setChannelColor(color);
        d.setContentDescription(new String[]{"调整红色", "调整绿色", "调整蓝色"}[channel]);
        d.setOnClickListener(v -> showColorDialog(channel, color));
        return d;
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
                    if (channel == 0) red = value;
                    else if (channel == 1) green = value;
                    else blue = value;
                    dialR.setValue(red); dialG.setValue(green); dialB.setValue(blue);
                    rememberManualColor();
                    selectedScene = 0;
                    updateSceneTiles();
                    ble.setRGB(red, green, blue);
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
                    LinearLayout.LayoutParams tileParams = new LinearLayout.LayoutParams(0, dp(72), 1f);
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
        int tint = connected ? 0xFFF59A2D : 0xFF9BB3D0;
        brightnessSeek.setProgressTintList(ColorStateList.valueOf(tint));
    }

    private View buildBottomBar() {
        LinearLayout bar = new LinearLine(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(8), 0, dp(10));

        bar.addView(iconButton(R.drawable.ic_refresh, "重扫", () -> {
            if (ble != null) ble.rescan();
        }), sizeParams(43, 43));

        actionButton = new LinearLine(this);
        LinearLayout action = (LinearLayout) actionButton;
        action.setGravity(Gravity.CENTER);
        actionIcon = new ImageView(this);
        actionIcon.setImageResource(R.drawable.ic_power);
        actionIcon.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        action.addView(actionIcon, sizeParams(19, 19));
        actionLabel = text("关闭灯光", 15, Color.WHITE, true);
        LinearLayout.LayoutParams alp = contentParams();
        alp.leftMargin = dp(9);
        action.addView(actionLabel, alp);
        action.setClickable(true);
        action.setOnClickListener(v -> onPrimaryAction());
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, dp(49), 1f);
        ap.leftMargin = dp(9);
        ap.rightMargin = dp(9);
        bar.addView(action, ap);

        bar.addView(iconButton(R.drawable.ic_more, "更多", this::showMoreDialog), sizeParams(43, 43));
        return bar;
    }

    private void onPrimaryAction() {
        if (!connected) {
            if (ble != null) ble.rescan();
            return;
        }
        if (ble != null) ble.setPower(!powerOn);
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
        timerEnabled = state.hasTimer();

        dialR.setValue(red); dialG.setValue(green); dialB.setValue(blue);
        brightnessNumber.setText(String.valueOf(brightness));
        brightnessSeek.setProgress(brightness - 1);
        setBrightnessTint();
        onTimeText.setText("开灯 " + LampProtocol.timeString(onHour, onMinute));
        offTimeText.setText("关灯 " + LampProtocol.timeString(offHour, offMinute));
        timerSwitch.setChecked(timerEnabled);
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
        actionLabel.setText(connected ? (powerOn ? "关闭灯光" : "打开灯光") : "重新连接");
    }

    private void bleStatus(boolean isConnected) {
        connected = isConnected;
        if (isConnected) {
            statusPillText.setText("已连接");
            statusPillIcon.setImageResource(R.drawable.ic_link);
            statusPill.setBackground(gradientRound(0xFF0CCA7A, 0xFF0CA55D, 100));
            rootView.setBackground(getResources().getDrawable(R.drawable.bg_online));
            actionButton.setBackground(gradientRound(0xFF02A7FF, 0xFF0063FA, 100));
        } else {
            statusPillText.setText("未连接");
            statusPillIcon.setImageResource(R.drawable.ic_wifi_off);
            statusPill.setBackground(gradientRound(0xFF97A9C0, 0xFF859BB6, 100));
            rootView.setBackground(getResources().getDrawable(R.drawable.bg_offline));
            actionButton.setBackground(gradientRound(0xFFA1B8CF, 0xFF6989A9, 100));
        }
        timerSwitch.setEnabled(isConnected);
        dialR.setEnabledControl(isConnected);
        dialG.setEnabledControl(isConnected);
        dialB.setEnabledControl(isConnected);
        brightnessSeek.setEnabled(isConnected);
        onTimeText.setEnabled(isConnected);
        offTimeText.setEnabled(isConnected);
        for (SceneTile tile : sceneTiles) tile.setEnabledControl(isConnected);
        updatePrimaryAction();
    }

    // MARK: - Dialogs

    private void showMoreDialog() {
        final String[] items = {"重新扫描", "断开连接", "自定义帧"};
        new AlertDialog.Builder(this).setTitle("设备操作")
                .setItems(items, (d, which) -> {
                    if (which == 0 && ble != null) ble.rescan();
                    else if (which == 1 && ble != null) ble.disconnect();
                    else showCustomFrameDialog();
                })
                .setNegativeButton("取消", null).show();
    }

    private void showCustomFrameDialog() {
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
                    if (ble != null) ble.sendCustom(value);
                    dialog.dismiss();
                }));
        dialog.show();
    }

    // MARK: - Builders

    private LinearLayout card() {
        LinearLayout card = new LinearLine(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(9), dp(14), dp(9));
        card.setBackground(rounded(CARD_BG, 19, CARD_STROKE, 1));
        card.setElevation(dp(5));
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

    private ImageView iconButton(int res, String desc, Runnable action) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setImageTintList(ColorStateList.valueOf(PRIMARY_TEXT));
        iv.setBackground(circle(0x5EFFFFFF));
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

    private GradientDrawable gradientRound(int start, int end, int radiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{start, end});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable gradientVertical(int start, int end) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{start, end});
        d.setShape(GradientDrawable.RECTANGLE);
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

    // MARK: - Scene tile (FrameLayout: image + label, check badge at top-right)

    private final class SceneTile extends FrameLayout {
        final int sceneIndex;
        final TextView label;
        final LinearLayout body;

        SceneTile(int sceneIndex) {
            super(MainActivity.this);
            this.sceneIndex = sceneIndex;
            setClickable(true);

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
            body.addView(label, wrapParams());
            addView(body, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            setChosen(false);

            setOnClickListener(v -> {
                if (!connected || ble == null) return;
                if (sceneIndex == 12) {
                    rememberManualColor();
                    selectedScene = 0;
                    updateSceneTiles();
                } else {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("manual", false).apply();
                    selectedScene = sceneIndex;
                    updateSceneTiles();
                    ble.setScene(sceneIndex);
                }
            });
        }

        void setChosen(boolean sel) {
            if (sel) {
                body.setBackground(gradientRound(0xFFFFB52A, 0xFFE78200, 13));
                label.setTextColor(Color.WHITE);
            } else {
                body.setBackground(rounded(0x8AFFFFFF, 13, Color.WHITE, 1));
                label.setTextColor(PRIMARY_TEXT);
            }
        }

        void setEnabledControl(boolean on) {
            setAlpha(on ? 1f : 0.85f);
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
