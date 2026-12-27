package my.control.center;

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

        try {
            Class<?> statusBar = XposedHelpers.findClass(
                    "com.android.systemui.statusbar.phone.PhoneStatusBarView",
                    lpparam.classLoader);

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
                    try {
                        if (onTouch((View) param.thisObject, (MotionEvent) param.args[0])) {
                            param.setResult(true); // штатная шторка жест не получает
                        }
                    } catch (Throwable t) {
                        tracking = false;
                        XposedBridge.log(TAG + "gesture failed");
                        XposedBridge.log(t);
                    }
                }
            }).size();
            XposedBridge.log(TAG + "hooked onTouchEvent: " + hooks);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook failed");
            XposedBridge.log(t);
        }
    }

    private static boolean inZone(View bar, MotionEvent event) {
        return event.getX() >= bar.getWidth() * ZONE_START;
    }

    private boolean onTouch(View bar, MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            tracking = inZone(bar, event);
            started = false;
            if (!tracking) return false;
            downY = event.getRawY();
            if (tracker == null) tracker = VelocityTracker.obtain();
            tracker.clear();
            tracker.addMovement(event);
            return true;
        }
        if (!tracking) return false;

        tracker.addMovement(event);
        float distance = event.getRawY() - downY;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!started && distance > ViewConfiguration.get(bar.getContext()).getScaledTouchSlop()) {
                show(bar);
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

    private void show(View bar) {
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        dialog = new ControlCenterDialog(bar.getContext().getApplicationContext());
        dialog.show();
    }
}
