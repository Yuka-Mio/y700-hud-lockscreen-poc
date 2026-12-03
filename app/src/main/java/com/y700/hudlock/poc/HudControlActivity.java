package com.y700.hudlock.poc;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class HudControlActivity extends Activity {
    private TextView statusView;
    private Button btnToggleService;
    private Button btnMode;
    private Button btnAudio;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0A0D14"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        root.setPadding(pad, dp(40), pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("Y700 HUD 锁屏替换 · PoC 控制台");
        title.setTextColor(Color.parseColor("#00E5FF"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("免 Root / 可随时一键停止或卸载回滚 · 不修改任何系统分区或系统锁屏配置");
        sub.setTextColor(Color.parseColor("#8FA3BF"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sub.setPadding(0, dp(6), 0, dp(18));
        root.addView(sub);

        statusView = new TextView(this);
        statusView.setBackgroundColor(Color.parseColor("#121926"));
        statusView.setTextColor(Color.parseColor("#DCE7F5"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.addView(statusView);

        addSpacer(root, 16);

        btnToggleService = makeButton("启动 HUD 锁屏守护", "#00B8D4", "#041318");
        btnToggleService.setOnClickListener(v -> {
            if (HudGuardService.isRunning) {
                Intent stop = new Intent(this, HudGuardService.class);
                stop.setAction("STOP");
                startService(stop);
            } else {
                startForegroundService(new Intent(this, HudGuardService.class));
            }
            root.postDelayed(this::refreshUi, 300);
        });
        root.addView(btnToggleService);

        addSpacer(root, 10);

        Button btnPreview = makeButton("立即预览 HUD 锁屏（不熄屏测试）", "#1E2A3A", "#E6F1FF");
        btnPreview.setOnClickListener(v -> {
            if (!HudGuardService.isRunning) {
                startForegroundService(new Intent(this, HudGuardService.class));
            }
            HudAudioEngine.init(this);
            Intent i = new Intent(HudGuardService.ACTION_DEBUG_CMD);
            i.setPackage(getPackageName());
            i.putExtra("cmd", "show");
            sendBroadcast(i);
        });
        root.addView(btnPreview);

        addSpacer(root, 10);

        btnMode = makeButton("容器模式：ACTIVITY (横屏180°)", "#1A2230", "#7CE8FF");
        btnMode.setOnClickListener(v -> {
            HudWebViewHost host = HudWebViewHost.get(this);
            String next = "ACTIVITY".equals(host.getLaunchMode()) ? "OVERLAY" : "ACTIVITY";
            host.setLaunchMode(next);
            refreshUi();
        });
        root.addView(btnMode);

        addSpacer(root, 10);

        btnAudio = makeButton("解锁音频引擎：SoundPool (<20ms)", "#1A2230", "#A6F4C5");
        btnAudio.setOnClickListener(v -> {
            HudWebViewHost host = HudWebViewHost.get(this);
            host.setUseWebAudio(!host.isUseWebAudio());
            refreshUi();
        });
        root.addView(btnAudio);

        addSpacer(root, 10);

        Button btnPerms = makeButton("检查 / 打开悬浮窗权限设置", "#261E33", "#D6BBFB");
        btnPerms.setOnClickListener(v -> {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        });
        root.addView(btnPerms);

        addSpacer(root, 10);

        Button btnNotifyPerm = makeButton("开启通知使用权（联动消息栏轮换 & 网易云播放器）", "#2B2412", "#FFE600");
        btnNotifyPerm.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Exception ignored) {}
        });
        root.addView(btnNotifyPerm);

        addSpacer(root, 10);

        Button btnSleepPerm = makeButton("开启一键息屏权限（左下角电源键息屏 · 长按用设备管理）", "#2B1519", "#FF8A95");
        btnSleepPerm.setOnClickListener(v -> {
            try {
                startActivity(HudScreenOffHelper.buildAccessibilitySettingsIntent());
            } catch (Exception e) {
                try {
                    startActivity(HudScreenOffHelper.buildEnableDeviceAdminIntent(this));
                } catch (Exception ignored) {}
            }
        });
        btnSleepPerm.setOnLongClickListener(v -> {
            try {
                startActivity(HudScreenOffHelper.buildEnableDeviceAdminIntent(this));
            } catch (Exception ignored) {}
            return true;
        });
        root.addView(btnSleepPerm);

        setContentView(scroll);
        if (getIntent() != null && getIntent().getBooleanExtra("autostart", false)) {
            if (!HudGuardService.isRunning) {
                startForegroundService(new Intent(this, HudGuardService.class));
            }
            if (getIntent().getBooleanExtra("background", false)) {
                finish();
                return;
            }
        }
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
    }

    private void refreshUi() {
        boolean running = HudGuardService.isRunning;
        boolean overlayPerm = Settings.canDrawOverlays(this);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoringBat = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        HudWebViewHost host = HudWebViewHost.get(this);

        StringBuilder sb = new StringBuilder();
        sb.append("守护服务状态 : ").append(running ? "RUNNING (监听 SCREEN_OFF/ON)" : "STOPPED (已回滚原生)").append("\n");
        sb.append("容器渲染模式 : ").append(host.getLaunchMode()).append("\n");
        sb.append("音频触发引擎 : ").append(host.isUseWebAudio() ? "WebAudio API" : "Native SoundPool").append("\n");
        boolean notifyAccess = HudNotificationListener.isNotificationAccessEnabled(this);
        sb.append("悬浮窗权限   : ").append(overlayPerm ? "GRANTED" : "MISSING").append("\n");
        sb.append("通知&网易云  : ").append(notifyAccess ? "GRANTED (已联动)" : "NOT_SET (点下方按钮开启)").append("\n");
        sb.append("一键息屏权限 : ").append(HudScreenOffHelper.getStatusLabel(this)).append("\n");
        sb.append("电池白名单   : ").append(ignoringBat ? "GRANTED" : "NOT_SET").append("\n");
        sb.append("SoundPool    : ").append(HudAudioEngine.isLoaded() ? "READY" : "IDLE");
        statusView.setText(sb.toString());

        btnToggleService.setText(running ? "停止守护（立即回滚原生锁屏）" : "启动 HUD 锁屏守护");
        btnToggleService.setBackgroundColor(Color.parseColor(running ? "#D92D20" : "#00B8D4"));
        btnToggleService.setTextColor(Color.parseColor(running ? "#FFFFFF" : "#041318"));

        btnMode.setText("切换容器模式：当前 " + host.getLaunchMode()
                + ("ACTIVITY".equals(host.getLaunchMode()) ? " (横屏180°)" : " (悬浮窗横屏180°)"));
        btnAudio.setText("切换音频引擎：当前 " + (host.isUseWebAudio() ? "WebAudio" : "Native SoundPool"));
    }

    private Button makeButton(String text, String bgHex, String fgHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setBackgroundColor(Color.parseColor(bgHex));
        b.setTextColor(Color.parseColor(fgHex));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(14), dp(16), dp(14));
        return b;
    }

    private void addSpacer(LinearLayout parent, int heightDp) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(1, dp(heightDp)));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
