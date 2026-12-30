package my.control.center;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Handler;
import android.os.Looper;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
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

    static boolean on;
    static Runnable listener; // открытый центр управления, чтобы перерисоваться

    private static int mode = MAIN;
    private static float level = -1; // -1: яркость, которую система ставит сама
    private static Flash back, front;
    private static boolean watching;
    private static final Set<String> lit = new HashSet<>();
    private static final Map<String, Integer> sent = new HashMap<>();

    private static final class Flash {
        String id;
        int max = 1, usual = 1; // ступени яркости; 1 — регулировки нет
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
                if (ours(id)) light(id, enabled);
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
                Integer max = info.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL);
                Integer usual =
                        info.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL);
                if (max != null) flash.max = max;
                if (usual != null) flash.usual = usual;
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
            sent.remove(id);
        }
        on = !lit.isEmpty();
        if (listener != null) listener.run();
    }

    static boolean hasFront() {
        return front != null;
    }

    /** Вспышка, по которой судим о яркости в выбранном режиме. */
    private static Flash main() {
        return mode == FRONT || back == null ? front : back;
    }

    static boolean dimmable() {
        Flash flash = main();
        return flash != null && flash.max > 1;
    }

    static int mode() {
        return mode;
    }

    /** Положение ползунка: 0 — выключен. */
    static float shownLevel() {
        Flash flash = main();
        if (!on || flash == null) return 0;
        if (flash.max <= 1) return 1;
        return level < 0 ? flash.usual / (float) flash.max : level;
    }

    static void turn(Context context, boolean enable) throws CameraAccessException {
        CameraManager cameras = context.getSystemService(CameraManager.class);
        apply(cameras, back, enable && mode != FRONT);
        apply(cameras, front, enable && mode != MAIN);
    }

    private static void apply(CameraManager cameras, Flash flash, boolean want)
            throws CameraAccessException {
        if (flash == null) return;
        if (!want) {
            if (lit.contains(flash.id)) {
                cameras.setTorchMode(flash.id, false);
                light(flash.id, false);
            }
            return;
        }
        if (flash.max > 1) {
            int step = level < 0 ? flash.usual
                    : Math.max(1, Math.min(flash.max, Math.round(level * flash.max)));
            if (lit.contains(flash.id) && Integer.valueOf(step).equals(sent.get(flash.id))) {
                return; // та же ступень
            }
            cameras.turnOnTorchWithStrengthLevel(flash.id, step);
            sent.put(flash.id, step);
        } else if (!lit.contains(flash.id)) {
            cameras.setTorchMode(flash.id, true);
        }
        light(flash.id, true);
    }

    /** Ползунок: внизу фонарик выключается. */
    static void setLevel(Context context, float value) {
        try {
            if (value < (dimmable() ? 0.02f : 0.5f)) {
                turn(context, false);
                return;
            }
            if (dimmable()) level = value;
            turn(context, true);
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
