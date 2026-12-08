package com.agy.bridge;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {

    private TextView mStatusBadge;
    private TextView mStatusDetail;
    private TextView mOutputView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0B1120"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(42), pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("Agy Accessibility Bridge");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.parseColor("#F8FAFC"));
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Ultra-fast local UI bridge for Antigravity (127.0.0.1:" + BridgeAccessibilityService.PORT + ")");
        subtitle.setTextSize(13);
        subtitle.setTextColor(Color.parseColor("#94A3B8"));
        subtitle.setPadding(0, dp(4), 0, dp(18));
        root.addView(subtitle);

        // Status Card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#1E293B"));
        cardBg.setCornerRadius(dp(14));
        cardBg.setStroke(dp(1), Color.parseColor("#334155"));
        card.setBackground(cardBg);
        root.addView(card);

        mStatusBadge = new TextView(this);
        mStatusBadge.setTextSize(16);
        mStatusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(mStatusBadge);

        mStatusDetail = new TextView(this);
        mStatusDetail.setTextSize(13);
        mStatusDetail.setTextColor(Color.parseColor("#CBD5E1"));
        mStatusDetail.setPadding(0, dp(6), 0, 0);
        card.addView(mStatusDetail);

        // Buttons
        root.addView(makeButton("1. Enable Accessibility Service", "#0284C7", v -> {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        }));

        root.addView(makeButton("2. Disable Battery Optimization", "#334155", v -> {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        }));

        root.addView(makeButton("3. Test Bridge (/health & /screen)", "#0D9488", v -> runSelfTest()));

        // Endpoints info
        TextView infoHeader = new TextView(this);
        infoHeader.setText("Local Endpoints (127.0.0.1:17321)");
        infoHeader.setTextSize(15);
        infoHeader.setTypeface(Typeface.DEFAULT_BOLD);
        infoHeader.setTextColor(Color.parseColor("#E2E8F0"));
        infoHeader.setPadding(0, dp(20), 0, dp(8));
        root.addView(infoHeader);

        TextView endpoints = new TextView(this);
        endpoints.setText(
                "GET  /health   - Service status & display size\n" +
                "GET  /screen   - Live UI nodes + (cx, cy) bounds\n" +
                "POST /tap      - {\"text\":\"...\"} or {\"x\":500,\"y\":800}\n" +
                "POST /type     - {\"text\":\"hello\",\"send\":true}\n" +
                "POST /scroll   - {\"direction\":\"down\"}\n" +
                "POST /global   - {\"action\":\"back|home|recents\"}\n" +
                "POST /open     - {\"package\":\"org.telegram.messenger\"}\n" +
                "POST /batch    - {\"steps\":[...]}"
        );
        endpoints.setTextSize(12);
        endpoints.setTypeface(Typeface.MONOSPACE);
        endpoints.setTextColor(Color.parseColor("#94A3B8"));
        endpoints.setBackgroundColor(Color.parseColor("#0F172A"));
        endpoints.setPadding(dp(12), dp(12), dp(12), dp(12));
        root.addView(endpoints);

        mOutputView = new TextView(this);
        mOutputView.setText("Tap 'Test Bridge' after enabling Accessibility Service.");
        mOutputView.setTextSize(12);
        mOutputView.setTypeface(Typeface.MONOSPACE);
        mOutputView.setTextColor(Color.parseColor("#A7F3D0"));
        mOutputView.setPadding(0, dp(14), 0, dp(24));
        root.addView(mOutputView);

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private void refreshStatus() {
        boolean active = BridgeAccessibilityService.isConnected();
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        boolean batteryOk = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());

        if (active) {
            mStatusBadge.setText("● BRIDGE ACTIVE (127.0.0.1:" + BridgeAccessibilityService.PORT + ")");
            mStatusBadge.setTextColor(Color.parseColor("#4ADE80"));
            mStatusDetail.setText("Accessibility connected. Battery unrestricted: " + (batteryOk ? "YES" : "NO (recommended)"));
        } else {
            mStatusBadge.setText("● ACCESSIBILITY DISABLED");
            mStatusBadge.setTextColor(Color.parseColor("#F87171"));
            mStatusDetail.setText("Tap 'Enable Accessibility Service' -> Installed apps -> Agy Accessibility Bridge -> ON.");
        }
    }

    private void runSelfTest() {
        refreshStatus();
        mOutputView.setText("Testing http://127.0.0.1:" + BridgeAccessibilityService.PORT + "/screen ...");
        new Thread(() -> {
            try {
                URL url = new URL("http://127.0.0.1:" + BridgeAccessibilityService.PORT + "/screen");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(2000);
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                String text = sb.toString();
                if (text.length() > 1400) {
                    text = text.substring(0, 1400) + "... (truncated)";
                }
                final String finalOut = text;
                runOnUiThread(() -> mOutputView.setText(finalOut));
            } catch (Exception e) {
                runOnUiThread(() -> mOutputView.setText("Error: " + e.getMessage() + "\nMake sure Accessibility Service is enabled."));
            }
        }).start();
    }

    private Button makeButton(String label, String hexColor, android.view.View.OnClickListener listener) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(14);
        btn.setTextColor(Color.WHITE);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(hexColor));
        bg.setCornerRadius(dp(10));
        btn.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        btn.setLayoutParams(lp);
        btn.setPadding(dp(14), dp(12), dp(14), dp(12));
        btn.setOnClickListener(listener);
        return btn;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
