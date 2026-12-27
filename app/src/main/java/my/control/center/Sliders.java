package my.control.center;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.Display;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Яркость и громкость медиа. Значения от 0 до 1, как их показывают ползунки. */
final class Sliders {

    private static final int SETTLE_MS = 600; // система применяет яркость не мгновенно

    private final DisplayManager displays;
    private final AudioManager audio;
    private long brightnessSetAt;
    private float minimum = 0;
    private float maximum = 1;

    Sliders(Context context) {
        displays = context.getSystemService(DisplayManager.class);
        audio = context.getSystemService(AudioManager.class);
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
        if (painter.dragged != Painter.VOLUME) {
            int index = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            painter.sliders[Painter.VOLUME] = index / (float) Math.max(max, 1);
        }
    }

    /** finished: палец отпущен, значение нужно сохранить. */
    void set(int which, float value, boolean finished) {
        try {
            if (which == Painter.VOLUME) {
                int index = Math.round(value * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                if (index != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0);
                }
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
