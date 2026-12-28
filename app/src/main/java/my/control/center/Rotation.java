package my.control.center;

import android.view.Display;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Убирает системные анимации поворота, пока открыт центр управления: иначе они накладываются
 * на поворот половинок.
 */
final class Rotation {

    private static final int JUMPCUT = 2; // LayoutParams.ROTATION_ANIMATION_JUMPCUT

    /** Поворот по данным оконного менеджера: у своего Display он может отставать на кадр. */
    static int current(Display display) {
        try {
            Class<?> global = XposedHelpers.findClass("android.view.WindowManagerGlobal", null);
            Object windows = XposedHelpers.callStaticMethod(global, "getWindowManagerService");
            return (Integer) XposedHelpers.callMethod(windows, "getDefaultDisplayRotation");
        } catch (Throwable t) {
            XposedBridge.log(t);
            return display.getRotation();
        }
    }

    /** SystemUI: не крутить снимок всего экрана. */
    static void hookSystemUi(ClassLoader loader) {
        try {
            XposedBridge.hookAllMethods(XposedHelpers.findClass(
                    "com.android.wm.shell.transition.DefaultTransitionHandler", loader),
                    "getRotationAnimationHint", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (ControlCenterDialog.visible) param.setResult(JUMPCUT);
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("MyControlCenter: rotation hook failed");
            XposedBridge.log(t);
        }
    }

    /**
     * system_server: пока наше окно не нарисовало кадр для нового поворота, держать старый
     * кадр на прежнем физическом месте (штатный «бесшовный» режим), а не гасить окно.
     */
    static void hookSystem(ClassLoader loader) {
        try {
            XposedBridge.hookAllMethods(XposedHelpers.findClass(
                    "com.android.server.wm.AsyncRotationController", loader),
                    "accept", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object window = param.args[0];
                            Object attrs = XposedHelpers.getObjectField(window, "mAttrs");
                            Object title = XposedHelpers.callMethod(attrs, "getTitle");
                            if (!ControlCenterDialog.TITLE.contentEquals((CharSequence) title)) {
                                return;
                            }
                            param.setObjectExtra("seamless", XposedHelpers.getBooleanField(
                                    window, "mForceSeamlesslyRotate"));
                            XposedHelpers.setBooleanField(window, "mForceSeamlesslyRotate", true);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object old = param.getObjectExtra("seamless");
                            if (old != null) {
                                XposedHelpers.setBooleanField(param.args[0],
                                        "mForceSeamlesslyRotate", (Boolean) old);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("MyControlCenter: system rotation hook failed");
            XposedBridge.log(t);
        }
    }
}
