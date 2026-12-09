package com.magefixer;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;

public class MainActivity extends Activity {

    private static final String TAG = "MageFixer";
    private static final String JSON_URL =
        "https://dongfeng-aeolus.ru/plugins/android/mage/accessibility.json";

    private TextView logView;
    private final StringBuilder logBuffer = new StringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(32, 32, 32, 32);

        TextView title = new TextView(this);
        title.setText("Mage Fixer v1.1");
        title.setTextSize(24);
        title.setTextColor(Color.BLACK);
        layout.addView(title);

        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextColor(Color.DKGRAY);
        logView.setPadding(0, 16, 0, 16);
        layout.addView(logView);

        Button fixButton = new Button(this);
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
            if (json == null) { log("❌ Ошибка загрузки JSON"); return; }

            JSONObject root = new JSONObject(json);
            log("Версия конфига: " + root.optInt("version", 0));

            JSONArray grants = root.getJSONArray("grants");
            int applied = 0, failed = 0;
            for (int i = 0; i < grants.length(); i++) {
                JSONObject grant = grants.getJSONObject(i);
                String pkg = grant.getString("package");
                log("\n--- Обработка: " + pkg + " ---");
                if (applyGrant(pkg, grant)) applied++; else failed++;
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
            if (grant.has("appops")) {
                JSONObject appops = grant.getJSONObject("appops");
                Iterator<String> keys = appops.keys();
                while (keys.hasNext()) {
                    String op = keys.next();
                    setAppOp(pkg, op, appops.getString(op));
                }
            }
            if (grant.has("runtime")) {
                JSONArray runtime = grant.getJSONArray("runtime");
                for (int i = 0; i < runtime.length(); i++)
                    grantRuntimePermission(pkg, runtime.getString(i));
            }
            if (grant.has("accessibility"))
                enableAccessibility(grant.getString("accessibility"));
            if (grant.optBoolean("force_stop", false))
                forceStopPackage(pkg);
            return true;
        } catch (Exception e) {
            log("   ⚠️ Ошибка: " + e.getMessage());
            return false;
        }
    }

    // --- op code из строки: только reflection, в SDK такого публичного метода нет ---
    private int opCode(String op) {
        try {
            Method m = AppOpsManager.class.getMethod("strOpToOp", String.class);
            Object r = m.invoke(null, op);
            return ((Integer) r).intValue();
        } catch (Exception e) {
            log("   ⚠️ op '" + op + "' не резолвится (rc=" + e.getMessage() + ")");
            return -1;
        }
    }

    // --- mode: публичные константы, без reflection ---
    private int modeCode(String s) {
        if (s == null) return AppOpsManager.MODE_ALLOWED;
        switch (s.toLowerCase()) {
            case "allow":     return AppOpsManager.MODE_ALLOWED;
            case "ignore":    return AppOpsManager.MODE_IGNORED;
            case "deny":      return AppOpsManager.MODE_ERRORED;
            case "default":   return AppOpsManager.MODE_DEFAULT;
            case "ask":       return AppOpsManager.MODE_ASK;
            default:          return AppOpsManager.MODE_ALLOWED;
        }
    }

    private void setAppOp(String pkg, String op, String mode) {
        int code = opCode(op);
        if (code < 0) { log("   ❌ appops set " + pkg + " " + op + " — op не найден"); return; }

        int uid;
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(pkg, 0);
            uid = ai.uid;
        } catch (Exception e) {
            log("   ❌ pkg " + pkg + " не установлен — пропускаю appops");
            return;
        }

        AppOpsManager aom = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        try {
            Method setMode = AppOpsManager.class.getMethod(
                "setMode", int.class, int.class, String.class, int.class);
            setMode.invoke(aom, code, uid, pkg, modeCode(mode));
            log("   ✅ appops set " + pkg + " " + op + " " + mode);
        } catch (Exception e) {
            log("   ❌ appops failed: " + e.getMessage());
        }
    }

    private void grantRuntimePermission(String pkg, String perm) {
        try {
            Method grant = PackageManager.class.getMethod(
                "grantRuntimePermission", String.class, String.class);
            grant.invoke(getPackageManager(), pkg, perm);
            log("   ✅ pm grant " + pkg + " " + perm);
        } catch (Exception e) {
            log("   ⚠️ pm grant failed: " + e.getMessage());
        }
    }

    private void enableAccessibility(String service) {
        try {
            String cur = Settings.Secure.getString(
                getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (cur == null) cur = "";
            String merged = (cur.isEmpty()) ? service
                    : (cur.contains(service) ? cur : cur + ":" + service);
            Settings.Secure.putString(
                getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, merged);
            Settings.Secure.putInt(
                getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            log("   ✅ accessibility: " + merged);
        } catch (Exception e) {
            log("   ❌ accessibility failed: " + e.getMessage());
        }
    }

    private void forceStopPackage(String pkg) {
        try {
            Object am = getSystemService(Context.ACTIVITY_SERVICE);
            Method m = am.getClass().getMethod("forceStopPackage", String.class);
            m.invoke(am, pkg);
            log("   ✅ force-stop: " + pkg);
        } catch (Exception e) {
            log("   ⚠️ force-stop failed: " + e.getMessage());
        }
    }

    private String downloadJson(String urlStr) {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            if (conn.getResponseCode() != 200) { log("HTTP " + conn.getResponseCode()); return null; }
            BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return sb.toString();
        } catch (Exception e) {
            log("Download error: " + e.getMessage());
            return null;
        }
    }
}