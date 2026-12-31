package my.control.center;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Handler;
import android.os.Looper;

import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XposedBridge;

/**
 * Фонарик: задняя и фронтальная вспышки, режим и яркость. Живёт всё время работы SystemUI,
 * а не пока открыт центр управления: на некоторых прошивках система не сообщает о включённом
 * фонарике, и при новой подписке он выглядит выключенным. Поэтому помним и то, что включили
 * сами.
 */
final class Torch {

    static final int MAIN = 0, FRONT = 1, BOTH = 2;

    static volatile boolean on;
    static Runnable listener; // открытый центр управления, чтобы перерисоваться

    private static int mode = MAIN;
    private static float level = -1; // -1: яркость, которую система ставит сама
    private static Flash back, front;
    private static boolean watching;
    private static final Set<String> lit = new HashSet<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Runnable brighten = () -> {
        if (level >= 0) RootLight.set(Painter.torchStep(level));
    };

    private static final class Flash {
        String id;
    }

    /** Подписывается один раз: повторная подписка снова прислала бы устаревшее состояние. */
    static void watch(Context context) {
        if (watching) return;
        watching = true;
        CameraManager cameras =
                context.getApplicationContext().getSystemService(CameraManager.class);
        find(cameras);
        cameras.registerTorchCallback(new CameraManager.TorchCallback() {
            @Override
            public void onTorchModeChanged(String id, boolean enabled) {
                if (!ours(id)) return;
                light(id, enabled);
                // система только что включила вспышку со своей яркостью — возвращаем выбранную
                if (enabled && back != null && back.id.equals(id)) {
                    main.removeCallbacks(brighten);
                    main.postDelayed(brighten, 100);
                }
            }

            @Override
            public void onTorchModeUnavailable(String id) {
                // камеру заняло приложение, фонарик при этом гаснет
                if (ours(id)) light(id, false);
            }
        }, new Handler(Looper.getMainLooper()));
    }

    private static void find(CameraManager cameras) {
        try {
            for (String id : cameras.getCameraIdList()) {
                CameraCharacteristics info = cameras.getCameraCharacteristics(id);
                if (!Boolean.TRUE.equals(info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                    continue;
                }
                Flash flash = new Flash();
                flash.id = id;
                Integer facing = info.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    if (front == null) front = flash;
                } else if (back == null) {
                    back = flash;
                }
            }
        } catch (CameraAccessException e) {
            XposedBridge.log(e);
        }
    }

    private static boolean ours(String id) {
        return back != null && back.id.equals(id) || front != null && front.id.equals(id);
    }

    private static void light(String id, boolean enabled) {
        if (enabled) {
            lit.add(id);
        } else {
            lit.remove(id);
        }
        on = !lit.isEmpty();
        // красную зону не запоминаем: в следующий раз фонарик не должен сразу жечь на полную
        if (!on && level > Painter.TORCH_SPLIT) level = Painter.TORCH_SPLIT;
        if (listener != null) listener.run();
    }

    static boolean hasFront() {
        return front != null;
    }

    /** Регулируется только задняя вспышка и только с root. */
    static boolean dimmable() {
        return RootLight.ready && back != null && mode != FRONT;
    }

    static int mode() {
        return mode;
    }

    /** Положение ползунка: 0 — выключен. */
    static float shownLevel() {
        if (!on) return 0;
        if (!dimmable()) return 1;
        return level < 0 ? Painter.TORCH_SPLIT : level;
    }

    static void turn(Context context, boolean enable) throws CameraAccessException {
        CameraManager cameras = context.getSystemService(CameraManager.class);
        apply(cameras, back, enable && mode != FRONT);
        apply(cameras, front, enable && mode != MAIN);
    }

    private static void apply(CameraManager cameras, Flash flash, boolean want)
            throws CameraAccessException {
        if (flash == null || want == lit.contains(flash.id)) return;
        cameras.setTorchMode(flash.id, want);
        light(flash.id, want);
    }

    /** Ползунок: внизу фонарик выключается. */
    static void setLevel(Context context, float value) {
        try {
            if (value < (dimmable() ? 0.02f : 0.5f)) {
                turn(context, false);
                return;
            }
            if (!dimmable()) {
                turn(context, true);
                return;
            }
            int before = level < 0 ? -1 : Painter.torchStep(level);
            level = value;
            boolean lighted = back != null && lit.contains(back.id);
            turn(context, true);
            if (lighted && Painter.torchStep(value) != before) RootLight.set(Painter.torchStep(value));
        } catch (Exception e) {
            XposedBridge.log(e); // камера занята
        }
    }
    /** Кнопка режима: другой режим включается, повторное нажатие выключает и включает. */
    static void choose(Context context, int which) {
        boolean enable = which != mode || !on;
        mode = which;
        try {
            turn(context, enable);
        } catch (Exception e) {
            XposedBridge.log(e);
        }
        if (listener != null) listener.run();
    }
}
