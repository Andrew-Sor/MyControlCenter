package my.control.center;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Display;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Яркость и громкость медиа. Значения от 0 до 1, как их показывают ползунки. */
final class Sliders {

    private static final int SETTLE_MS = 600; // система применяет значение не мгновенно
    private static Handler background;

    private final DisplayManager displays;
    private final AudioManager audio;
    private long brightnessSetAt;
    private long volumeSetAt;
    private int sentVolume = -1;
    private Runnable pendingVolume;
    private float minimum = 0;
    private float maximum = 1;
    private final int maxVolume;

    Sliders(Context context) {
        displays = context.getSystemService(DisplayManager.class);
        audio = context.getSystemService(AudioManager.class);
        maxVolume = Math.max(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 1);
        if (background == null) {
            HandlerThread thread = new HandlerThread("MyControlCenter");
            thread.start();
            background = new Handler(thread.getLooper());
        }
    }

    void read(Painter painter) {
        if (painter.dragged != Painter.BRIGHTNESS
                && SystemClock.uptimeMillis() - brightnessSetAt > SETTLE_MS) {
            try {
                // getBrightnessInfo скрыт, им же пользуется штатный ползунок
                Object info = XposedHelpers.callMethod(
                        displays.getDisplay(Display.DEFAULT_DISPLAY), "getBrightnessInfo");
                minimum = XposedHelpers.getFloatField(info, "brightnessMinimum");
                maximum = XposedHelpers.getFloatField(info, "brightnessMaximum");
                painter.sliders[Painter.BRIGHTNESS] =
                        toSlider(XposedHelpers.getFloatField(info, "brightness"));
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        }
        if (painter.dragged != Painter.VOLUME && painter.mixDragged != 0
                && SystemClock.uptimeMillis() - volumeSetAt > SETTLE_MS) {
            sentVolume = -1;
            int index = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            painter.sliders[Painter.VOLUME] = index / (float) maxVolume;
        }
    }

    // потоки ползунков микшера после «Медиа»
    private static final int[] STREAMS = {AudioManager.STREAM_VOICE_CALL,
            AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_ALARM};
    private final long[] mixSetAt = new long[STREAMS.length];
    private final int[] mixSent = {-1, -1, -1, -1};

    void readMix(Painter painter) {
        for (int i = 0; i < STREAMS.length; i++) {
            if (painter.mixDragged == i + 1
                    || SystemClock.uptimeMillis() - mixSetAt[i] <= SETTLE_MS) {
                continue;
            }
            mixSent[i] = -1;
            painter.mixLevels[i] = audio.getStreamVolume(STREAMS[i]) / (float) max(STREAMS[i]);
        }
    }

    /** slider: номер ползунка микшера, 1..4 (0 — это обычная громкость медиа). */
    void setMix(int slider, float value) {
        int i = slider - 1;
        int stream = STREAMS[i];
        mixSetAt[i] = SystemClock.uptimeMillis();
        // у вызова и будильника система не даёт опуститься до нуля
        int index = Math.max(audio.getStreamMinVolume(stream), Math.round(value * max(stream)));
        if (index == mixSent[i]) return;
        mixSent[i] = index;
        background.post(() -> {
            try {
                audio.setStreamVolume(stream, index, 0);
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        });
    }

    private int max(int stream) {
        return Math.max(audio.getStreamMaxVolume(stream), 1);
    }

    /** finished: палец отпущен, значение нужно сохранить. */
    void set(int which, float value, boolean finished) {
        try {
            if (which == Painter.VOLUME) {
                setVolume(Math.round(value * maxVolume));
                return;
            }
            brightnessSetAt = SystemClock.uptimeMillis();
            XposedHelpers.callMethod(displays,
                    finished ? "setBrightness" : "setTemporaryBrightness",
                    Display.DEFAULT_DISPLAY, toBrightness(value));
        } catch (Throwable t) {
            XposedBridge.log("MyControlCenter: slider " + which + " failed");
            XposedBridge.log(t);
        }
    }

    /** Вызов системный и может ждать, поэтому идёт не в потоке интерфейса. */
    private void setVolume(int index) {
        volumeSetAt = SystemClock.uptimeMillis();
        if (index == sentVolume) return;
        sentVolume = index;
        if (pendingVolume != null) background.removeCallbacks(pendingVolume);
        pendingVolume = () -> {
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0);
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        };
        background.post(pendingVolume);
    }

    // Та же кривая, что у штатного ползунка (BrightnessUtils): глазу яркость кажется ровной.
    private static final float R = 0.5f;
    private static final float A = 0.17883277f;
    private static final float B = 0.28466892f;
    private static final float C = 0.55991073f;

    private float toBrightness(float slider) {
        float linear = slider <= R
                ? (slider / R) * (slider / R)
                : (float) Math.exp((slider - C) / A) + B;
        return minimum + (maximum - minimum) * Painter.clamp(linear / 12);
    }

    private float toSlider(float brightness) {
        float linear = Painter.clamp((brightness - minimum) / (maximum - minimum)) * 12;
        float slider = linear <= 1
                ? (float) Math.sqrt(linear) * R
                : A * (float) Math.log(linear - B) + C;
        return Painter.clamp(slider);
    }
}
