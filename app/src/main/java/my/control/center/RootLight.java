package my.control.center;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import de.robv.android.xposed.XposedBridge;

/**
 * Яркость задней вспышки через root: Android на этом телефоне умеет только включать и
 * выключать фонарик. Служебный файл драйвера принимает номер ступени (0..15), но новый ток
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
    private static int wanted = -1; // ступень, которую осталось записать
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

    /** Выставляет ступень горящему фонарику. Промежуточные значения при движении пропускаются. */
    static void set(int step) {
        synchronized (LOCK) {
            if (!ready) return;
            wanted = step;
            if (pending) return;
            pending = true;
        }
        new Thread(RootLight::write).start();
    }

    private static void write() {
        while (true) {
            int step;
            synchronized (LOCK) {
                step = wanted;
                wanted = -1;
                if (step < 0) {
                    pending = false;
                    return;
                }
            }
            if (!Torch.on) continue; // пока ждали, фонарик выключили
            try {
                run(String.format("echo %02x06 > %s; echo 0002 > %s; echo OK", step, NODE, NODE));
                // выключили во время записи — не оставляем диод гореть
                if (!Torch.on) run("echo 0003 > " + NODE + "; echo OK");
            } catch (Exception e) {
                XposedBridge.log(e);
                ready = false; // оболочка умерла, в следующий раз запустим заново
            }
        }
    }

    private static String run(String command) throws Exception {
        commands.write((command + "\n").getBytes(StandardCharsets.UTF_8));
        commands.flush();
        String line = answers.readLine();
        if (line == null) throw new IllegalStateException("su закрылся");
        return line;
    }
}
