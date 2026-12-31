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
    static volatile int burning; // какие вспышки горят: бит MAIN и бит FRONT
    static Runnable listener; // открытый центр управления, чтобы перерисоваться

    private static int mode = MAIN; // что включит свёрнутая плитка
    // положения ползунков; -1: яркость, которую система ставит сама
    private static final float[] level = {-1, -1};
    private static Flash back, front;
    private static boolean watching;
    private static final Set<String> lit = new HashSet<>();
    // вспышки, которые мы зажгли сами через root: Android о них не знает
    private static final Set<String> own = new HashSet<>();
    private static CameraManager service;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Runnable[] brighten = {() -> restore(MAIN), () -> restore(FRONT)};

    private static final class Flash {
        String id;
    }

    private static void restore(int which) {
        if (level[which] >= 0) RootLight.set(which, step(which));
    }

    /** Ступень драйвера для вспышки; пока яркость не выбирали — примерно штатная. */
    private static int step(int which) {
        float value = level[which] >= 0 ? level[which] : usual(which);
        return Painter.torchStep(which, value);
    }

    private static float usual(int which) {
        return which == MAIN ? Painter.TORCH_SPLIT : 1;
    }

    /** Подписывается один раз: повторная подписка снова прислала бы устаревшее состояние. */
    static void watch(Context context) {
        if (watching) return;
        watching = true;
        CameraManager cameras =
                context.getApplicationContext().getSystemService(CameraManager.class);
        service = cameras;
        find(cameras);
        cameras.registerTorchCallback(new CameraManager.TorchCallback() {
            @Override
            public void onTorchModeChanged(String id, boolean enabled) {
                if (!ours(id)) return;
                // о своих вспышках система не знает и «выключено» сообщает и про горящие
                if (!enabled && own.contains(id)) return;
                own.remove(id);
                light(id, enabled);
                // система только что включила вспышку со своей яркостью — возвращаем выбранную
                int which = back != null && back.id.equals(id) ? MAIN : FRONT;
                if (enabled) {
                    main.removeCallbacks(brighten[which]);
                    main.postDelayed(brighten[which], 100);
                }
            }

            @Override
            public void onTorchModeUnavailable(String id) {
                // камеру заняло приложение, фонарик при этом гаснет
                if (!ours(id)) return;
                if (own.remove(id)) {
                    RootLight.off(back != null && back.id.equals(id) ? MAIN : FRONT);
                }
                light(id, false);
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

    private static Flash flash(int which) {
        return which == MAIN ? back : front;
    }

    private static boolean burns(int which) {
        Flash flash = flash(which);
        return flash != null && lit.contains(flash.id);
    }

    private static void light(String id, boolean enabled) {
        if (enabled) {
            lit.add(id);
        } else {
            lit.remove(id);
        }
        on = !lit.isEmpty();
        burning = (burns(MAIN) ? 1 : 0) | (burns(FRONT) ? 2 : 0);
        if (burning != 0) mode = burning == 3 ? BOTH : burning == 2 ? FRONT : MAIN;
        // красную зону не запоминаем: в следующий раз фонарик не должен сразу жечь на полную
        for (int which = MAIN; which <= FRONT; which++) {
            if (which == MAIN && !burns(which) && level[which] > Painter.TORCH_SPLIT) {
                level[which] = Painter.TORCH_SPLIT;
            }
        }
        if (listener != null) listener.run();
    }

    static boolean hasFront() {
        return front != null;
    }

    /** Яркость регулируется только с root. */
    static boolean dimmable() {
        return RootLight.ready;
    }

    /** Горящий набор вспышек: MAIN, FRONT, BOTH или -1. */
    static int mode() {
        return on ? mode : -1;
    }

    /** Положение ползунка вспышки: 0 — выключена. */
    static float shownLevel(int which) {
        if (!burns(which)) return 0;
        if (!dimmable()) return 1;
        return level[which] < 0 ? usual(which) : level[which];
    }

    static void turn(Context context, boolean enable) throws CameraAccessException {
        CameraManager cameras = context.getSystemService(CameraManager.class);
        int which = mode; // light() меняет mode по ходу переключения
        apply(cameras, back, enable && which != FRONT);
        apply(cameras, front, enable && which != MAIN);
        mode = which; // после выключения плитка включит тот же набор
    }

    private static void apply(CameraManager cameras, Flash flash, boolean want)
            throws CameraAccessException {
        if (flash == null || want == lit.contains(flash.id)) return;
        int which = flash == back ? MAIN : FRONT;
        if (want && RootLight.ready) {
            // Android зажёг бы на своей яркости, и была бы вспышка до перенастройки
            own.add(flash.id);
            light(flash.id, true);
            RootLight.set(which, step(which));
            return;
        }
        if (!want && own.remove(flash.id)) {
            light(flash.id, false);
            if (RootLight.ready) {
                RootLight.off(which);
                return;
            }
            service.setTorchMode(flash.id, true); // root пропал: гасим через систему
        }
        cameras.setTorchMode(flash.id, want);
        light(flash.id, want);
    }

    /** Ползунок одной вспышки: внизу она выключается. */
    static void setLevel(Context context, int which, float value) {
        Flash flash = flash(which);
        if (flash == null) return;
        try {
            CameraManager cameras = context.getSystemService(CameraManager.class);
            if (value < (dimmable() ? 0.02f : 0.5f)) {
                apply(cameras, flash, false);
                return;
            }
            boolean lighted = lit.contains(flash.id);
            int before = level[which] < 0 ? -1 : step(which);
            if (dimmable()) level[which] = value;
            apply(cameras, flash, true);
            if (lighted && dimmable() && step(which) != before) restore(which);
        } catch (Exception e) {
            XposedBridge.log(e); // камера занята
        }
    }

    /** Кнопка режима: включает ровно этот набор вспышек, повторное нажатие гасит. */
    static void choose(Context context, int which) {
        boolean enable = !on || which != mode;
        mode = which;
        try {
            turn(context, enable);
        } catch (Exception e) {
            XposedBridge.log(e);
        }
        if (listener != null) listener.run();
    }
}
