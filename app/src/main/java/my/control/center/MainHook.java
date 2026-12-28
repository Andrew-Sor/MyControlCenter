package my.control.center;

import android.content.Context;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "MyControlCenter: ";
    private static final String SYSTEMUI = "com.android.systemui";

    // с какой доли ширины статус-бара начинается зона центра управления;
    // левее открывается обычная шторка с уведомлениями
    private static final float ZONE_START = 0.5f;

    private ControlCenterDialog dialog;
    private VelocityTracker tracker;
    private GestureDetector doubleTap;
    private float downY;
    private boolean tracking;
    private boolean started;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        if ("android".equals(lpparam.packageName)) {
            Rotation.hookSystem(lpparam.classLoader);
            return;
        }
        if (!SYSTEMUI.equals(lpparam.packageName)) return;

        SystemActions.hook(lpparam.classLoader);
        Rotation.hookSystemUi(lpparam.classLoader);
        hookStatusBar(lpparam.classLoader);
        hookLockscreen(lpparam.classLoader);
    }

    private void hookStatusBar(ClassLoader loader) {
        try {
            Class<?> statusBar = XposedHelpers.findClass(
                    "com.android.systemui.statusbar.phone.PhoneStatusBarView", loader);

            XposedBridge.hookAllMethods(statusBar, "onInterceptTouchEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    MotionEvent event = (MotionEvent) param.args[0];
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                            && inZone((View) param.thisObject, event)) {
                        param.setResult(true);
                    }
                }
            });
            int hooks = XposedBridge.hookAllMethods(statusBar, "onTouchEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    View bar = (View) param.thisObject;
                    MotionEvent event = (MotionEvent) param.args[0];
                    if (handle(bar, event, inZone(bar, event))) {
                        param.setResult(true); // штатная шторка жест не получает
                    }
                }
            }).size();
            XposedBridge.log(TAG + "hooked onTouchEvent: " + hooks);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook failed");
            XposedBridge.log(t);
        }
    }

    /** На экране блокировки касания получает не статус-бар, а окно шторки. */
    private void hookLockscreen(ClassLoader loader) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.systemui.shade.NotificationShadeWindowView", loader,
                    "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            View window = (View) param.thisObject;
                            MotionEvent event = (MotionEvent) param.args[0];
                            boolean zone = event.getActionMasked() == MotionEvent.ACTION_DOWN
                                    && inLockscreenZone(window, event);
                            if (handle(window, event, zone)) param.setResult(true);
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "lockscreen hook failed");
            XposedBridge.log(t);
        }
    }

    private static boolean inZone(View bar, MotionEvent event) {
        return event.getX() >= bar.getWidth() * ZONE_START;
    }

    /** Правая часть статус-бара экрана блокировки, пока он виден. */
    private static boolean inLockscreenZone(View window, MotionEvent event) {
        int id = window.getResources().getIdentifier("keyguard_header", "id", SYSTEMUI);
        View header = window.findViewById(id);
        // в развёрнутой шторке и в режиме ожидания этот статус-бар скрыт
        return header != null && header.isShown() && header.getAlpha() > 0.1f
                && event.getY() < header.getHeight() && inZone(window, event);
    }

    /** true: жест наш, дальше в SystemUI он идти не должен. */
    private boolean handle(View view, MotionEvent event, boolean zone) {
        try {
            return onTouch(view, event, zone);
        } catch (Throwable t) {
            tracking = false;
            XposedBridge.log(TAG + "gesture failed");
            XposedBridge.log(t);
            return false;
        }
    }

    private boolean onTouch(View view, MotionEvent event, boolean zone) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            tracking = zone;
            started = false;
            if (!tracking) return false;
            downY = event.getRawY();
            if (tracker == null) tracker = VelocityTracker.obtain();
            tracker.clear();
            tracker.addMovement(event);
            detectDoubleTap(view.getContext(), event);
            return true;
        }
        if (!tracking) return false;

        tracker.addMovement(event);
        if (!started) detectDoubleTap(view.getContext(), event);
        float distance = event.getRawY() - downY;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!started && distance > ViewConfiguration.get(view.getContext()).getScaledTouchSlop()) {
                show(view);
                started = true;
            }
            if (started) dialog.view().drag(distance);
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            tracking = false;
            if (started) {
                tracker.computeCurrentVelocity(1000);
                dialog.view().release(tracker.getYVelocity());
            }
        }
        return true;
    }

    /**
     * Штатная шторка этих касаний не видит, поэтому выключение экрана двойным нажатием
     * повторяем сами, по той же системной настройке.
     */
    private void detectDoubleTap(Context context, MotionEvent event) {
        if (doubleTap == null) {
            Context app = context.getApplicationContext();
            doubleTap = new GestureDetector(app, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    if (doubleTapEnabled(app)) {
                        XposedHelpers.callMethod(app.getSystemService(PowerManager.class),
                                "goToSleep", e.getEventTime());
                    }
                    return true;
                }
            });
        }
        doubleTap.onTouchEvent(event);
    }

    private static boolean doubleTapEnabled(Context context) {
        int id = context.getResources()
                .getIdentifier("config_dt2sGestureEnabledByDefault", "bool", "android");
        boolean byDefault = id != 0 && context.getResources().getBoolean(id);
        return Settings.System.getInt(context.getContentResolver(),
                "double_tap_sleep_gesture", byDefault ? 1 : 0) != 0;
    }

    private void show(View view) {
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        dialog = new ControlCenterDialog(view.getContext().getApplicationContext());
        dialog.show();
    }
}
