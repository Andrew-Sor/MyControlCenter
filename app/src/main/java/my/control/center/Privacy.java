package my.control.center;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.UserHandle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Кто сейчас или только что пользовался камерой, микрофоном и геолокацией. */
final class Privacy {

    private static final long RECENT_MS = 15_000;          // камера и микрофон
    private static final long RECENT_LOCATION_MS = 60_000; // геолокацию спрашивают разово
    private static final int TRUSTED = 1 | 2 | 8;          // AppOpsManager.OP_FLAGS_ALL_TRUSTED
    private static final int USER_SENSITIVE = 1 << 8;      // как в системном индикаторе

    private static final String[] OPS = {
            "android:camera", "android:record_audio", "android:fine_location",
            "android:coarse_location", "android:monitor_location_high_power"};

    private final Context context;

    Privacy(Context context) {
        this.context = context;
    }

    void read(Painter painter) {
        // по одной строке на пару «приложение + чем пользуется»
        Map<String, Painter.Access> found = new LinkedHashMap<>();
        try {
            AppOpsManager manager = context.getSystemService(AppOpsManager.class);
            List<?> packages = (List<?>) XposedHelpers.callMethod(manager, "getPackagesForOps",
                    (Object) OPS);
            long now = System.currentTimeMillis();
            if (packages != null) {
                for (Object app : packages) add(found, app, now);
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        List<Painter.Access> list = new ArrayList<>(found.values());
        // сначала то, что идёт прямо сейчас
        Collections.sort(list, (a, b) -> a.active != b.active
                ? (a.active ? -1 : 1) : a.type - b.type);
        int count = Math.min(list.size(), Painter.MAX_ACCESSES);
        painter.accesses = list.subList(0, count).toArray(new Painter.Access[0]);
    }

    private void add(Map<String, Painter.Access> found, Object app, long now) {
        String name = (String) XposedHelpers.callMethod(app, "getPackageName");
        int uid = (int) XposedHelpers.callMethod(app, "getUid");
        // сама система не в счёт
        if (uid % 100000 < 10000 || name.equals(context.getPackageName())) return;
        for (Object op : (List<?>) XposedHelpers.callMethod(app, "getOps")) {
            String code = (String) XposedHelpers.callMethod(op, "getOpStr");
            int type = code.endsWith("camera") ? Painter.CAMERA
                    : code.endsWith("record_audio") ? Painter.MICROPHONE : Painter.LOCATION;
            boolean active = (boolean) XposedHelpers.callMethod(op, "isRunning");
            long last = (long) XposedHelpers.callMethod(op, "getLastAccessTime", TRUSTED);
            long recent = type == Painter.LOCATION ? RECENT_LOCATION_MS : RECENT_MS;
            if (!active && now - last > recent) continue;
            if (!shown(name, uid, type)) continue;

            String key = uid + ":" + name + ":" + type;
            Painter.Access access = found.get(key);
            if (access == null) {
                access = describe(name, uid);
                access.type = type;
                found.put(key, access);
            }
            access.active |= active;
        }
    }

    /** Служебные приложения система в индикаторе не показывает, и мы тоже. */
    private boolean shown(String name, int uid, int type) {
        String permission = type == Painter.CAMERA ? "android.permission.CAMERA"
                : type == Painter.MICROPHONE ? "android.permission.RECORD_AUDIO"
                : "android.permission.ACCESS_COARSE_LOCATION";
        try {
            int flags = (int) XposedHelpers.callMethod(context.getPackageManager(),
                    "getPermissionFlags", permission, name,
                    UserHandle.getUserHandleForUid(uid));
            return (flags & USER_SENSITIVE) != 0;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return true;
        }
    }

    private Painter.Access describe(String name, int uid) {
        Painter.Access access = new Painter.Access();
        access.app = name;
        try {
            PackageManager manager = context.getPackageManager();
            ApplicationInfo info = (ApplicationInfo) XposedHelpers.callMethod(manager,
                    "getApplicationInfoAsUser", name, 0, uid / 100000);
            access.app = info.loadLabel(manager).toString();
            access.icon = info.loadIcon(manager);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        return access;
    }
}
