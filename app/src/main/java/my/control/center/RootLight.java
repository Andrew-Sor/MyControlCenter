package my.control.center;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import de.robv.android.xposed.XposedBridge;

/**
 * Вспышки через root: Android на этом телефоне умеет только включать и выключать
 * фонарик, причём всегда на своей яркости. Служебный файл драйвера принимает номер ступени (0..15), но новый ток
 * применяется только в момент включения, поэтому следом идёт повторная команда «включить».
 * Всё выполняется по очереди в отдельном потоке через одну оболочку su.
 */
final class RootLight {

    private static final String NODE = "/sys/class/misc/sprd_flash/test";

    static volatile boolean ready;

    private static final Object LOCK = new Object();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Process shell;
    private static OutputStream commands;
    private static BufferedReader answers;
    private static boolean starting;
    private static final int NONE = -1, OFF = -2;
    private static final int[] wanted = {NONE, NONE}; // что осталось записать
    private static boolean pending;

    /** Просит root (в первый раз Magisk покажет запрос) и проверяет, есть ли нужный файл. */
    static void prepare(Runnable done) {
        synchronized (LOCK) {
            if (ready || starting) return;
            starting = true;
        }
        new Thread(() -> {
            try {
                shell = new ProcessBuilder("su").redirectErrorStream(true).start();
                commands = shell.getOutputStream();
                answers = new BufferedReader(new InputStreamReader(shell.getInputStream()));
                ready = "OK".equals(run("[ -e " + NODE + " ] && echo OK || echo NO"));
                if (!ready) shell.destroy();
            } catch (Exception e) {
                XposedBridge.log(e); // нет root или в нём отказали
            }
            synchronized (LOCK) {
                starting = false;
            }
            if (ready) main.post(done);
        }).start();
    }

    /** Зажигает вспышку на ступени или меняет ступень горящей. */
    static void set(int flash, int step) {
        queue(flash, step);
    }

    static void off(int flash) {
        queue(flash, OFF);
    }

    /** Промежуточные значения при движении ползунка пропускаются: важно только последнее. */
    private static void queue(int flash, int value) {
        synchronized (LOCK) {
            if (!ready) return;
            wanted[flash] = value;
            if (pending) return;
            pending = true;
        }
        new Thread(RootLight::write).start();
    }

    private static void write() {
        while (true) {
            int flash, step;
            synchronized (LOCK) {
                flash = wanted[0] != NONE ? 0 : 1;
                step = wanted[flash];
                wanted[flash] = NONE;
                if (step == NONE) {
                    pending = false;
                    return;
                }
            }
            // старший бит числа выбирает вспышку, младший разряд — команду
            int chosen = flash << 15;
            String close = String.format("echo %04x > %s; echo OK", chosen | 3, NODE);
            try {
                if (step == OFF) {
                    run(close);
                    continue;
                }
                if (!burns(flash)) continue; // пока ждали, вспышку выключили
                run(String.format("echo %04x > %s; echo %04x > %s; echo OK",
                        chosen | step << 8 | 6, NODE, chosen | 2, NODE));
                // выключили во время записи — не оставляем диод гореть
                if (!burns(flash)) run(close);
            } catch (Exception e) {
                XposedBridge.log(e);
                ready = false; // оболочка умерла, в следующий раз запустим заново
            }
        }
    }

    private static boolean burns(int flash) {
        return (Torch.burning & 1 << flash) != 0;
    }

    private static String run(String command) throws Exception {
        commands.write((command + "\n").getBytes(StandardCharsets.UTF_8));
        commands.flush();
        String line = answers.readLine();
        if (line == null) throw new IllegalStateException("su закрылся");
        return line;
    }
}
