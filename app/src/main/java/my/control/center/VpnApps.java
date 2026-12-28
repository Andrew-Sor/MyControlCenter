package my.control.center;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.VpnService;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import de.robv.android.xposed.XposedBridge;

/** Установленные VPN-приложения: всё, что объявляет у себя VpnService. */
final class VpnApps {

    private final Context context;
    private final List<String> packages = new ArrayList<>();

    VpnApps(Context context) {
        this.context = context;
    }

    void load(Painter painter) {
        packages.clear();
        PackageManager manager = context.getPackageManager();
        // по названию, без повторов, если у приложения несколько служб
        Map<String, ApplicationInfo> apps = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try {
            for (ResolveInfo found : manager.queryIntentServices(
                    new Intent(VpnService.SERVICE_INTERFACE), 0)) {
                ApplicationInfo app = found.serviceInfo.applicationInfo;
                if (manager.getLaunchIntentForPackage(app.packageName) == null) continue;
                apps.put(app.loadLabel(manager) + "\n" + app.packageName, app);
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }

        int count = Math.min(apps.size(), Painter.MAX_APPS);
        String[] names = new String[count];
        Drawable[] icons = new Drawable[count];
        int i = 0;
        for (ApplicationInfo app : apps.values()) {
            if (i == count) break;
            packages.add(app.packageName);
            names[i] = app.loadLabel(manager).toString();
            icons[i] = app.loadIcon(manager);
            i++;
        }
        painter.listNames = names;
        painter.listIcons = null;
        painter.listSelected = -1;
        painter.listImages = icons;
    }

    /** Открывает приложение из строки списка; если приложений нет, настройки VPN. */
    void open(int row) {
        try {
            Intent intent = row < packages.size()
                    ? context.getPackageManager().getLaunchIntentForPackage(packages.get(row))
                    : new Intent(Settings.ACTION_VPN_SETTINGS);
            SystemActions.launch(context, intent);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }
}
