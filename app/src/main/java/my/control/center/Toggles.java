package my.control.center;

import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.input.InputManager;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Looper;
import android.os.Handler;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.lang.reflect.Proxy;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Переключатели плиток. Всё через системные службы, без root. */
final class Toggles {

    // сколько показываем нажатое состояние, пока система переключается
    private static final int WAIT_MS = 4000;
    private static final int TETHERING_WIFI = 0;

    private final Context context;
    private final boolean[] wanted = new boolean[10];
    private final long[] until = new long[10];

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
            case Painter.AIRPLANE:
                XposedHelpers.callMethod(context.getSystemService(ConnectivityManager.class),
                        "setAirplaneMode", on);
                break;
            case Painter.VPN:
                disconnectVpn(); // включается только из самого приложения
                break;
            case Painter.DND:
                context.getSystemService(NotificationManager.class).setInterruptionFilter(on
                        ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        : NotificationManager.INTERRUPTION_FILTER_ALL);
                break;
            case Painter.TORCH:
                try {
                    context.getSystemService(CameraManager.class).setTorchMode(torchCamera(), on);
                    Torch.set(on);
                } catch (CameraAccessException e) {
                    throw new IllegalStateException(e); // камера занята
                }
                break;
            case Painter.SAVER:
                // во время зарядки система отказывается включать режим
                if (!(boolean) XposedHelpers.callMethod(
                        context.getSystemService(PowerManager.class),
                        "setPowerSaveModeEnabled", on)) {
                    throw new IllegalStateException("power save mode rejected");
                }
                break;
            default:
                break;
        }
    }

    /** Камера со вспышкой, по возможности задняя; null, если вспышки нет. */
    String torchCamera() {
        CameraManager cameras = context.getSystemService(CameraManager.class);
        String found = null;
        try {
            for (String id : cameras.getCameraIdList()) {
                CameraCharacteristics info = cameras.getCameraCharacteristics(id);
                if (!Boolean.TRUE.equals(info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                    continue;
                }
                Integer facing = info.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
                if (found == null) found = id;
            }
        } catch (CameraAccessException e) {
            XposedBridge.log(e);
        }
        return found;
    }

    /** Нажатие клавиши PrintScreen: система снимает экран так же, как кнопками на корпусе. */
    void screenshot() {
        try {
            InputManager input = context.getSystemService(InputManager.class);
            long now = SystemClock.uptimeMillis();
            for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                KeyEvent key = new KeyEvent(now, now, action, KeyEvent.KEYCODE_SYSRQ, 0, 0,
                        KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM,
                        InputDevice.SOURCE_KEYBOARD);
                XposedHelpers.callMethod(input, "injectInputEvent", key, 0);
            }
        } catch (Throwable t) {
            XposedBridge.log("MyControlCenter: screenshot failed");
            XposedBridge.log(t);
        }
    }

    /** То же, что удержание плитки «Скриншот» в DerpFest: снимок сразу открывается в обрезке. */
    void partialScreenshot() {
        try {
            Class<?> type = XposedHelpers.findClass(
                    "com.android.internal.util.ScreenshotHelper", null);
            Object helper = XposedHelpers.newInstance(type, context);
            // TAKE_SCREENSHOT_SELECTED_REGION и SCREENSHOT_GLOBAL_ACTIONS
            XposedHelpers.callMethod(helper, "takeScreenshot",
                    2, 0, new Handler(Looper.getMainLooper()), null);
        } catch (Throwable t) {
            XposedBridge.log("MyControlCenter: partial screenshot failed");
            XposedBridge.log(t);
        }
    }

    /**
     * Звук → вибрация → без звука → звук. «Внутренний» режим, как у штатной панели
     * громкости: обычный setRingerMode при «без звука» включил бы ещё и «Не беспокоить».
     */
    void nextRinger(Painter painter) {
        int next = painter.ringer == AudioManager.RINGER_MODE_NORMAL
                ? AudioManager.RINGER_MODE_VIBRATE
                : painter.ringer == AudioManager.RINGER_MODE_VIBRATE
                ? AudioManager.RINGER_MODE_SILENT : AudioManager.RINGER_MODE_NORMAL;
        try {
            XposedHelpers.callMethod(context.getSystemService(AudioManager.class),
                    "setRingerModeInternal", next);
            painter.ringer = next;
            painter.silent = next != AudioManager.RINGER_MODE_NORMAL;
        } catch (Throwable t) {
            XposedBridge.log("MyControlCenter: ringer failed");
            XposedBridge.log(t);
        }
    }

    /** Так же отключает VPN сам SystemUI: «передаёт» его пустому встроенному профилю. */
    private void disconnectVpn() {
        Object manager = context.getSystemService("vpn_management");
        int user = Process.myUid() / 100000;
        Object config = XposedHelpers.callMethod(manager, "getVpnConfig", user);
        if (config == null) return;
        String legacy = "[Legacy VPN]";
        String current = XposedHelpers.getBooleanField(config, "legacy")
                ? legacy : (String) XposedHelpers.getObjectField(config, "user");
        XposedHelpers.callMethod(manager, "prepareVpn", current, legacy, user);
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
