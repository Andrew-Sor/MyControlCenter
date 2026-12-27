package my.control.center;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Убирает системные анимации поворота, пока открыт центр управления: иначе они накладываются
 * на поворот половинок.
 */
final class Rotation {

    private static final int JUMPCUT = 2; // LayoutParams.ROTATION_ANIMATION_JUMPCUT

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

    /** system_server: не гасить и не проявлять заново наше окно, а дождаться его кадра. */
    static void hookSystem(ClassLoader loader) {
        try {
            XposedBridge.hookAllMethods(XposedHelpers.findClass(
                    "com.android.server.wm.AsyncRotationController", loader),
                    "accept", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object attrs = XposedHelpers.getObjectField(param.args[0], "mAttrs");
                            Object title = XposedHelpers.callMethod(attrs, "getTitle");
                            if (ControlCenterDialog.TITLE.contentEquals((CharSequence) title)) {
                                param.setResult(null);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("MyControlCenter: system rotation hook failed");
            XposedBridge.log(t);
        }
    }
}
