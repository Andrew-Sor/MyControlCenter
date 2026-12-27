package my.control.center;

import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.view.SurfaceControl;
import android.view.Window;
import android.view.WindowManager;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Полноэкранное окно поверх статус-бара с размытием позади. */
final class ControlCenterDialog extends Dialog implements ControlCenterView.Host {

    // скрытый тип окна TYPE_VOLUME_OVERLAY, у SystemUI есть на него права
    private static final int WINDOW_TYPE = 2020;
    // на этой прошивке сильное размытие даёт полосы и ромбы, поэтому 20
    private static final int BLUR_RADIUS_DP = 20;

    static final String TITLE = "MyControlCenter"; // по нему окно узнаётся в system_server
    static boolean visible; // открыт и не закрывается

    private final ControlCenterView view;
    private boolean windowBlur;
    private int lastRadius = -1;

    // закрываемся при выключении экрана и кнопке «Домой»
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            view.close();
        }
    };

    ControlCenterDialog(Context context) {
        super(context, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);

        view = new ControlCenterView(getContext(), this);
        setContentView(view);

        Window window = getWindow();
        window.setType(WINDOW_TYPE);
        window.setFormat(PixelFormat.TRANSLUCENT);
        window.setBackgroundDrawable(new ColorDrawable(0));
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setNavigationBarContrastEnforced(false);
        window.setWindowAnimations(0); // анимацию делаем сами
        window.setDecorFitsSystemWindows(false);
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT);

        WindowManager.LayoutParams params = window.getAttributes();
        params.setTitle(TITLE);
        params.setFitInsetsTypes(0); // под статус-бар и навигацию тоже
        params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        window.setAttributes(params);

        setOnDismissListener(d -> {
            visible = false;
            getContext().unregisterReceiver(receiver);
        });
    }

    ControlCenterView view() {
        return view;
    }

    @Override
    public void show() {
        windowBlur = getContext().getSystemService(WindowManager.class)
                .isCrossWindowBlurEnabled();
        if (windowBlur) getWindow().addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);

        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
        getContext().registerReceiver(receiver, filter);
        super.show();
        visible = true;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        view.back();
    }

    @Override
    public void onOpenChanged(float open) {
        if (!isShowing()) return;
        // при закрытии сразу пропускаем касания в приложение под окном
        if (view.isClosing()) {
            visible = false;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        }
        float density = getContext().getResources().getDisplayMetrics().density;
        int radius = Math.round(BLUR_RADIUS_DP * density * open);
        if (radius != lastRadius && applyBlur(radius)) lastRadius = radius;
    }

    private boolean applyBlur(int radius) {
        try {
            Window window = getWindow();
            if (windowBlur) {
                WindowManager.LayoutParams params = window.getAttributes();
                params.setBlurBehindRadius(radius);
                window.setAttributes(params);
                return true;
            }
            // запасной путь: размытие напрямую на поверхности, как делает SystemUI
            Object root = XposedHelpers.callMethod(window.getDecorView(), "getViewRootImpl");
            if (root == null) return false;
            SurfaceControl surface =
                    (SurfaceControl) XposedHelpers.callMethod(root, "getSurfaceControl");
            if (surface == null || !surface.isValid()) return false;
            try (SurfaceControl.Transaction transaction = new SurfaceControl.Transaction()) {
                XposedHelpers.callMethod(transaction, "setBackgroundBlurRadius", surface, radius);
                transaction.apply();
            }
            return true;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return false;
        }
    }

    /** После поворота поверхность могла смениться, размытие задаём заново. */
    @Override
    public void onResized() {
        lastRadius = -1;
        if (!view.isClosing()) onOpenChanged(view.openAmount());
    }

    /** То же меню, что и при удержании кнопки на корпусе. */
    @Override
    public void onPowerMenu() {
        try {
            Class<?> global = XposedHelpers.findClass("android.view.WindowManagerGlobal", null);
            Object windows = XposedHelpers.callStaticMethod(global, "getWindowManagerService");
            XposedHelpers.callMethod(windows, "showGlobalActions");
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    @Override
    public void onClosed() {
        if (isShowing()) dismiss();
    }
}
