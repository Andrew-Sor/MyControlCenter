package my.control.center;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Process;
import android.os.SystemClock;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import java.lang.reflect.Proxy;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Переключатели подключений. Всё через системные службы, без root. */
final class Toggles {

    // сколько показываем нажатое состояние, пока система переключается
    private static final int WAIT_MS = 4000;
    private static final int TETHERING_WIFI = 0;

    private final Context context;
    private final boolean[] wanted = new boolean[6];
    private final long[] until = new long[6];

    Toggles(Context context) {
        this.context = context;
    }

    void toggle(Painter painter, int item) {
        boolean on = !painter.isOn(item);
        try {
            set(item, on);
        } catch (Throwable t) {
            XposedBridge.log("MyControlCenter: toggle " + item + " failed");
            XposedBridge.log(t);
            return;
        }
        wanted[item] = on;
        until[item] = SystemClock.uptimeMillis() + WAIT_MS;
        painter.setOn(item, on);
    }

    /** Поверх прочитанного состояния: держим нажатое, пока система не догонит. */
    void apply(Painter painter) {
        long now = SystemClock.uptimeMillis();
        for (int i = 0; i < until.length; i++) {
            if (now >= until[i]) continue;
            if (painter.isOn(i) == wanted[i]) until[i] = 0;
            else painter.setOn(i, wanted[i]);
        }
    }

    @SuppressWarnings({"deprecation", "MissingPermission"})
    private void set(int item, boolean on) {
        switch (item) {
            case Painter.WIFI:
                context.getSystemService(WifiManager.class).setWifiEnabled(on);
                break;
            case Painter.DATA:
                context.getSystemService(TelephonyManager.class)
                        .createForSubscriptionId(SubscriptionManager.getDefaultDataSubscriptionId())
                        .setDataEnabled(on);
                break;
            case Painter.BLUETOOTH: {
                BluetoothAdapter adapter =
                        context.getSystemService(BluetoothManager.class).getAdapter();
                if (on) adapter.enable();
                else adapter.disable();
                break;
            }
            case Painter.GPS:
                XposedHelpers.callMethod(context.getSystemService(LocationManager.class),
                        "setLocationEnabledForUser", on, Process.myUserHandle());
                break;
            case Painter.HOTSPOT:
                setHotspot(on);
                break;
            default:
                XposedHelpers.callMethod(context.getSystemService(ConnectivityManager.class),
                        "setAirplaneMode", on);
                break;
        }
    }

    /** TetheringManager скрыт из SDK, поэтому всё через отражение, как делает SystemUI. */
    private void setHotspot(boolean on) {
        Object tethering = context.getSystemService("tethering");
        if (!on) {
            XposedHelpers.callMethod(tethering, "stopTethering", TETHERING_WIFI);
            return;
        }
        Class<?> builderClass = XposedHelpers.findClass(
                "android.net.TetheringManager$TetheringRequest$Builder", null);
        Object request = XposedHelpers.callMethod(
                XposedHelpers.newInstance(builderClass, TETHERING_WIFI), "build");
        Class<?> callbackClass = XposedHelpers.findClass(
                "android.net.TetheringManager$StartTetheringCallback", null);
        Object callback = Proxy.newProxyInstance(callbackClass.getClassLoader(),
                new Class<?>[]{callbackClass}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "hashCode": return System.identityHashCode(proxy);
                        case "equals": return proxy == args[0];
                        case "toString": return "MyControlCenter tethering";
                        case "onTetheringFailed":
                            XposedBridge.log("MyControlCenter: hotspot error " + args[0]);
                            return null;
                        default: return null;
                    }
                });
        XposedHelpers.callMethod(tethering, "startTethering",
                request, context.getMainExecutor(), callback);
    }
}
