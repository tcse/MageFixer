package com.tcse.magefixer;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.pm.IPackageManager;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;
import android.widget.TextView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;

public class MainActivity extends Activity {

    private static final String TAG = "MageFixer";
    private static final String JSON_URL = "https://dongfeng-aeolus.ru/plugins/android/mage/accessibility.json";

    private TextView logView;
    private Button fixButton;
    private StringBuilder logBuffer = new StringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Простой UI
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(32, 32, 32, 32);

        TextView title = new TextView(this);
        title.setText("Mage Fixer v1.0");
        title.setTextSize(24);
        title.setTextColor(Color.BLACK);
        layout.addView(title);

        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextColor(Color.DKGRAY);
        logView.setPadding(0, 16, 0, 16);
        layout.addView(logView);

        fixButton = new Button(this);
        fixButton.setText("Восстановить разрешения");
        fixButton.setOnClickListener(v -> new Thread(this::applyGrants).start());
        layout.addView(fixButton);

        ScrollView scrollView = new ScrollView(this);
        scrollView.addView(layout);
        setContentView(scrollView);

        log("Mage Fixer запущен. Нажмите кнопку для восстановления прав.");
    }

    private void log(String msg) {
        logBuffer.append(msg).append("\n");
        runOnUiThread(() -> logView.setText(logBuffer.toString()));
        Log.d(TAG, msg);
    }

    private void applyGrants() {
        try {
            log("Загрузка JSON...");
            String json = downloadJson(JSON_URL);
            if (json == null) {
                log("❌ Ошибка загрузки JSON");
                return;
            }

            JSONObject root = new JSONObject(json);
            int version = root.optInt("version", 0);
            log("Версия конфига: " + version);

            JSONArray grants = root.getJSONArray("grants");
            int applied = 0;
            int failed = 0;

            for (int i = 0; i < grants.length(); i++) {
                JSONObject grant = grants.getJSONObject(i);
                String pkg = grant.getString("package");
                log("\n--- Обработка: " + pkg + " ---");

                boolean success = applyGrant(pkg, grant);
                if (success) {
                    applied++;
                } else {
                    failed++;
                }
            }

            log("\n=== ИТОГ ===");
            log("✅ Применено: " + applied);
            log("❌ Ошибок: " + failed);

        } catch (Exception e) {
            log("❌ Критическая ошибка: " + e.getMessage());
            Log.e(TAG, "Error", e);
        }
    }

    private boolean applyGrant(String pkg, JSONObject grant) {
        try {
            // 1) AppOps разрешения
            if (grant.has("appops")) {
                JSONObject appops = grant.getJSONObject("appops");
                Iterator<String> keys = appops.keys();
                while (keys.hasNext()) {
                    String op = keys.next();
                    String mode = appops.getString(op);
                    setAppOp(pkg, op, mode);
                }
            }

            // 2) Runtime разрешения
            if (grant.has("runtime")) {
                JSONArray runtime = grant.getJSONArray("runtime");
                for (int i = 0; i < runtime.length(); i++) {
                    String perm = runtime.getString(i);
                    grantRuntimePermission(pkg, perm);
                }
            }

            // 3) Accessibility сервис
            if (grant.has("accessibility")) {
                String svc = grant.getString("accessibility");
                enableAccessibility(svc);
            }

            // 4) Force-stop если нужно
            if (grant.optBoolean("force_stop", false)) {
                forceStopPackage(pkg);
            }

            return true;
        } catch (Exception e) {
            log("   ⚠️ Ошибка: " + e.getMessage());
            return false;
        }
    }

    private void setAppOp(String pkg, String op, String mode) {
        try {
            AppOpsManager appOps = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
            int opCode = AppOpsManager.opStrToOp(op);
            int modeCode = AppOpsManager.modeStringToMode(mode);

            // Используем скрытый API через reflection
            java.lang.reflect.Method setModeMethod = AppOpsManager.class.getMethod(
                "setMode", int.class, int.class, String.class, int.class
            );
            setModeMethod.invoke(appOps, opCode, Process.myUid(), pkg, modeCode);

            log("   ✅ appops set " + pkg + " " + op + " " + mode);
        } catch (Exception e) {
            log("   ❌ appops failed: " + e.getMessage());
        }
    }

    private void grantRuntimePermission(String pkg, String perm) {
        try {
            PackageManager pm = getPackageManager();
            java.lang.reflect.Method grantMethod = PackageManager.class.getMethod(
                "grantRuntimePermission", String.class, String.class
            );
            grantMethod.invoke(pm, pkg, perm);
            log("   ✅ pm grant " + pkg + " " + perm);
        } catch (Exception e) {
            log("   ❌ pm grant failed: " + e.getMessage());
        }
    }

    private void enableAccessibility(String service) {
        try {
            String current = Settings.Secure.getString(
                getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            );

            String merged;
            if (current == null || current.isEmpty()) {
                merged = service;
            } else if (current.contains(service)) {
                log("   ℹ️ accessibility уже включён: " + service);
                return;
            } else {
                merged = current + ":" + service;
            }

            Settings.Secure.putString(
                getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                merged
            );
            Settings.Secure.putInt(
                getContentResolver(),
                Settings.Secure.ACCESSIBILITY_ENABLED,
                1
            );

            log("   ✅ accessibility: " + merged);
        } catch (Exception e) {
            log("   ❌ accessibility failed: " + e.getMessage());
        }
    }

    private void forceStopPackage(String pkg) {
        try {
            java.lang.reflect.Method forceStopMethod = 
                android.app.ActivityManager.class.getMethod("forceStopPackage", String.class);
            android.app.ActivityManager am = 
                (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            forceStopMethod.invoke(am, pkg);
            log("   ✅ force-stop: " + pkg);
        } catch (Exception e) {
            log("   ⚠️ force-stop failed: " + e.getMessage());
        }
    }

    private String downloadJson(String urlStr) {
        try {
            URL url = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);

            if (conn.getResponseCode() != 200) {
                log("HTTP " + conn.getResponseCode());
                return null;
            }

            BufferedReader reader = new BufferedReader(
                new InputStreamReader(conn.getInputStream())
            );
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            reader.close();
            return sb.toString();
        } catch (Exception e) {
            log("Download error: " + e.getMessage());
            return null;
        }
    }
}