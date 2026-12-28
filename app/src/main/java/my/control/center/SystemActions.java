package my.control.center;

import android.app.Dialog;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** То, что делается через внутренности SystemUI: плитки приложений и запись экрана. */
final class SystemActions {

    private static final String TAG = "MyControlCenter: ";
    private static final String SHAZAM = "com.shazam.android";
    private static final int LISTEN_MS = 8000; // сколько держать связь с плиткой после нажатия

    // плитки приложений, добавленные в системную шторку: пакет -> плитка SystemUI
    private static final Map<String, Object> tiles = new HashMap<>();
    private static Object recording; // RecordingController
    private static Object activityStarter;

    /** Ставится при загрузке SystemUI, пока плитки и контроллер ещё не созданы. */
    static void hook(ClassLoader loader) {
        try {
            Class<?> tile = XposedHelpers.findClass(
                    "com.android.systemui.qs.external.CustomTile", loader);
            XposedBridge.hookAllConstructors(tile, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    tiles.put(packageOf(param.thisObject), param.thisObject);
                }
            });
            XposedBridge.hookAllMethods(tile, "handleDestroy", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    tiles.remove(packageOf(param.thisObject), param.thisObject);
                }
            });
        } catch (Throwable t) {
            log("tile hook failed", t);
        }
        try {
            XposedBridge.hookAllConstructors(XposedHelpers.findClass(
                    "com.android.systemui.statusbar.phone.ActivityStarterImpl", loader),
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            activityStarter = param.thisObject;
                        }
                    });
        } catch (Throwable t) {
            log("activity starter hook failed", t);
        }
        try {
            XposedBridge.hookAllConstructors(XposedHelpers.findClass(
                    "com.android.systemui.screenrecord.RecordingController", loader),
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            recording = param.thisObject;
                        }
                    });
        } catch (Throwable t) {
            log("recording hook failed", t);
        }
    }

    /** Открывает приложение; на экране блокировки сначала просит разблокировать. */
    static void launch(Context context, Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        if (keyguard.isKeyguardLocked() && activityStarter != null) {
            try {
                XposedHelpers.callMethod(activityStarter,
                        "postStartActivityDismissingKeyguard", intent, 0);
                return;
            } catch (Throwable t) {
                log("unlock launch failed", t);
            }
        }
        context.startActivity(intent);
    }

    private static String packageOf(Object tile) {
        return ((ComponentName) XposedHelpers.getObjectField(tile, "mComponent")).getPackageName();
    }

    /** С экрана блокировки сначала разблокируем: иначе нажатие плитки теряется. */
    static void shazam(Context context) {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        if (keyguard.isKeyguardLocked() && activityStarter != null) {
            try {
                Runnable press = () -> new Handler(Looper.getMainLooper())
                        .postDelayed(() -> pressShazam(context), 400);
                XposedHelpers.callMethod(activityStarter, "executeRunnableDismissingKeyguard",
                        press, null, true, false, false);
                return;
            } catch (Throwable t) {
                log("unlock for shazam failed", t);
            }
        }
        pressShazam(context);
    }

    /** Нажимает настоящую плитку Shazam; если её нет в шторке, просто открывает приложение. */
    private static void pressShazam(Context context) {
        Object tile = tiles.get(SHAZAM);
        if (tile != null) {
            try {
                click(tile);
                return;
            } catch (Throwable t) {
                log("shazam tile failed", t);
            }
        } else {
            XposedBridge.log(TAG + "shazam tile not found, add it to the system shade");
        }
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(SHAZAM);
        if (intent != null) launch(context, intent);
    }

    private static void click(Object tile) {
        // Пока шторка закрыта, плитка не связана с приложением: сначала подключаемся
        Object listener = new Object();
        XposedHelpers.callMethod(tile, "setListening", listener, true);
        // В той же очереди, что и подключение. handleClick, а не click: тот отсеивает
        // нажатия, про которые SystemUI не видел самого касания
        Handler handler = (Handler) XposedHelpers.getObjectField(tile, "mHandler");
        handler.post(() -> {
            try {
                XposedHelpers.callMethod(tile, "handleClick", new Object[]{null});
            } catch (Throwable t) {
                log("tile click failed", t);
            }
        });
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> XposedHelpers.callMethod(tile, "setListening", listener, false), LISTEN_MS);
    }

    /** Идёт запись или обратный отсчёт перед ней. */
    static boolean isRecording() {
        if (recording == null) return false;
        try {
            return (Boolean) XposedHelpers.callMethod(recording, "isRecording")
                    || (Boolean) XposedHelpers.callMethod(recording, "isStarting");
        } catch (Throwable t) {
            log("recording state failed", t);
            return false;
        }
    }

    static void stopRecording() {
        try {
            boolean starting = (Boolean) XposedHelpers.callMethod(recording, "isStarting");
            XposedHelpers.callMethod(recording, starting ? "cancelCountdown" : "stopRecording");
        } catch (Throwable t) {
            log("stop recording failed", t);
        }
    }

    /** Если запустить отсчёт не вышло, показываем системное окно. */
    static void startCountdown(Context context, long delay, PendingIntent start,
            PendingIntent stop) {
        try {
            XposedHelpers.callMethod(recording, "startCountdown", delay, 1000L, start, stop);
        } catch (Throwable t) {
            log("start recording failed", t);
            recordDialog(context);
        }
    }

    /** Системное окно «Начать запись?» со всеми настройками прошивки. */
    static void recordDialog(Context context) {
        if (recording == null) {
            XposedBridge.log(TAG + "no RecordingController");
            return;
        }
        try {
            for (Method method : recording.getClass().getDeclaredMethods()) {
                if (!method.getName().equals("createScreenRecordDialog")) continue;
                // набор параметров меняется между версиями, поэтому подбираем по типам
                Class<?>[] types = method.getParameterTypes();
                Object[] args = new Object[types.length];
                for (int i = 0; i < types.length; i++) {
                    if (types[i] == Context.class) {
                        args[i] = context;
                    } else if (types[i].getSimpleName().startsWith("FeatureFlags")) {
                        args[i] = XposedHelpers.getObjectField(recording, "mFlags");
                    }
                }
                method.setAccessible(true);
                ((Dialog) method.invoke(recording, args)).show();
                return;
            }
            XposedBridge.log(TAG + "createScreenRecordDialog not found");
        } catch (Throwable t) {
            log("record dialog failed", t);
        }
    }

    private static void log(String message, Throwable t) {
        XposedBridge.log(TAG + message);
        XposedBridge.log(t);
    }
}
