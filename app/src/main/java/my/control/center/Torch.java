package my.control.center;

import android.content.Context;
import android.hardware.camera2.CameraManager;
import android.os.Handler;
import android.os.Looper;

/**
 * Состояние фонарика. Живёт всё время работы SystemUI, а не пока открыт центр управления:
 * на некоторых прошивках система не сообщает о включённом фонарике, и при новой подписке
 * он выглядит выключенным. Поэтому помним и то, что включили сами.
 */
final class Torch {

    static boolean on;
    static Runnable listener; // открытый центр управления, чтобы перерисоваться

    private static boolean watching;

    /** Подписывается один раз: повторная подписка снова прислала бы устаревшее состояние. */
    static void watch(Context context, String cameraId) {
        if (watching || cameraId == null) return;
        watching = true;
        context.getApplicationContext().getSystemService(CameraManager.class)
                .registerTorchCallback(new CameraManager.TorchCallback() {
                    @Override
                    public void onTorchModeChanged(String id, boolean enabled) {
                        if (id.equals(cameraId)) set(enabled);
                    }

                    @Override
                    public void onTorchModeUnavailable(String id) {
                        // камеру заняло приложение, фонарик при этом гаснет
                        if (id.equals(cameraId)) set(false);
                    }
                }, new Handler(Looper.getMainLooper()));
    }

    static void set(boolean enabled) {
        on = enabled;
        if (listener != null) listener.run();
    }
}
