package my.control.center;

import android.content.Context;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Точка камеры и микрофона в углу экрана: отдельное окно поверх всего. */
final class PrivacyDot {

    /**
     * Гасим саму точку, а не угол, в котором она лежит: прозрачностью угла управляет
     * SystemUI и вернула бы её назад.
     */
    static void setHidden(Context context, boolean hidden) {
        try {
            int id = context.getResources()
                    .getIdentifier("privacy_dot", "id", context.getPackageName());
            if (id == 0) return;
            Class<?> global = XposedHelpers.findClass("android.view.WindowManagerGlobal", null);
            Object instance = XposedHelpers.callStaticMethod(global, "getInstance");
            List<View> roots = new ArrayList<>();
            synchronized (XposedHelpers.getObjectField(instance, "mLock")) {
                for (Object root : (List<?>) XposedHelpers.getObjectField(instance, "mViews")) {
                    roots.add((View) root);
                }
            }
            for (View root : roots) {
                // у этих окон свой поток
                root.post(() -> hide(root, id, hidden));
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    /** Углов четыре, и все точки с одним id: findViewById нашёл бы только первую. */
    private static void hide(View view, int id, boolean hidden) {
        if (view.getId() == id) view.setAlpha(hidden ? 0 : 1);
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) hide(group.getChildAt(i), id, hidden);
        }
    }
}
