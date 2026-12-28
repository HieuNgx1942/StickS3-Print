package com.sticks3.companion;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import java.util.List;

/**
 * Standard Android & Chinese domestic OEM (HyperOS/MIUI, OriginOS/Vivo, ColorOS/Oppo/OnePlus/Realme,
 * HarmonyOS/Honor, OneUI) background-whitelist and autostart helper.
 */
public class BackgroundWhitelistHelper {

    public static boolean isBatteryOptimizationIgnored(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean requestIgnoreBatteryOptimization(Context ctx) {
        String pkg = ctx.getPackageName();
        if (Build.VERSION.SDK_INT >= 23 && !isBatteryOptimizationIgnored(ctx)) {
            Intent req = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            req.setData(Uri.parse("package:" + pkg));
            if (tryStart(ctx, req)) return true;
        }
        return openBatterySettings(ctx);
    }

    public static boolean openBatterySettings(Context ctx) {
        if (Build.VERSION.SDK_INT >= 23) {
            Intent list = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            if (tryStart(ctx, list)) return true;
        }
        return openAppDetails(ctx);
    }

    public static boolean openOemAutostartSettings(Context ctx) {
        String[][] targets = new String[][]{
            // Xiaomi / Redmi / HyperOS / MIUI
            {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
            {"com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"},
            // Vivo / iQOO / OriginOS / FuntouchOS
            {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"},
            {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
            {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
            // Oppo / OnePlus / Realme / ColorOS
            {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
            {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
            {"com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"},
            {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
            {"com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"},
            // Huawei / Honor / MagicOS
            {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
            {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"},
            {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
            // Samsung OneUI
            {"com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"},
            {"com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"},
            // Meizu / Asus
            {"com.meizu.safe", "com.meizu.safe.security.SHOW_APPSEC"},
            {"com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"}
        };

        PackageManager pm = ctx.getPackageManager();
        for (String[] pair : targets) {
            Intent i = new Intent();
            i.setComponent(new ComponentName(pair[0], pair[1]));
            try {
                List<ResolveInfo> resolved = pm.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY);
                if (resolved != null && !resolved.isEmpty()) {
                    if (tryStart(ctx, i)) return true;
                }
            } catch (Throwable ignored) {}
        }
        return openAppDetails(ctx);
    }

    public static boolean openAppDetails(Context ctx) {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        i.setData(Uri.parse("package:" + ctx.getPackageName()));
        return tryStart(ctx, i);
    }

    public static String getDeviceRomLabel() {
        String m = Build.MANUFACTURER != null ? Build.MANUFACTURER : "Android";
        String mod = Build.MODEL != null ? Build.MODEL : "";
        return (m + " " + mod).trim();
    }

    private static boolean tryStart(Context ctx, Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
