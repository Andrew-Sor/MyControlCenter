package my.control.center;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Настройки записи и её запуск, как это делает системное окно ScreenRecordDialog.
 * Настройки хранятся там же и под теми же именами, поэтому оба окна их разделяют.
 */
final class Recorder {

    private static final String SERVICE = "com.android.systemui.screenrecord.RecordingService";
    private static final String ACTION = "com.android.systemui.screenrecord.";
    private static final int REQUEST_CODE = 2;

    // по порядку строк окна (Painter.REC_AUDIO и далее)
    private static final String[] KEYS = {"use_audio", "show_taps", "show_dot",
            "use_low_quality", "use_longer_timeout", "skip_timer", "use_hevc"};
    private static final String[] EXTRAS = {null, "extra_showTaps", "extra_showStopDot",
            "extra_lowQuality", "extra_longerDuration", null, "extra_HEVC"};

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(context.getPackageName(), Context.MODE_PRIVATE);
    }

    static void load(Context context, Painter painter) {
        SharedPreferences prefs = prefs(context);
        for (int i = 0; i < KEYS.length; i++) {
            int initial = i == Painter.REC_HEVC ? 1 : 0;
            painter.recOptions[i] = prefs.getInt("screenrecord_" + KEYS[i], initial) == 1;
        }
        int source = prefs.getInt("screenrecord_audio_source", 0);
        painter.recSource = source >= 0 && source < 3 ? source : 0;
    }

    static void save(Context context, Painter painter) {
        SharedPreferences.Editor editor = prefs(context).edit();
        for (int i = 0; i < KEYS.length; i++) {
            editor.putInt("screenrecord_" + KEYS[i], painter.recOptions[i] ? 1 : 0);
        }
        editor.putInt("screenrecord_audio_source", painter.recSource).apply();
    }

    /** Отсчёт и запись с настройками, выбранными в окне. */
    static void start(Context context, boolean[] options, int source) {
        Intent start = new Intent()
                .setClassName(context.getPackageName(), SERVICE)
                .setAction(ACTION + "START")
                .putExtra("extra_resultCode", -1) // Activity.RESULT_OK
                // порядок в системе: без звука, устройство, микрофон, оба
                .putExtra("extra_useAudio", options[Painter.REC_AUDIO] ? source + 1 : 0);
        for (int i = 0; i < EXTRAS.length; i++) {
            if (EXTRAS[i] != null) start.putExtra(EXTRAS[i], options[i]);
        }
        Intent stop = new Intent()
                .setClassName(context.getPackageName(), SERVICE)
                .setAction(ACTION + "STOP");
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        SystemActions.startCountdown(context, options[Painter.REC_SKIP] ? 100 : 3000,
                PendingIntent.getForegroundService(context, REQUEST_CODE, start, flags),
                PendingIntent.getService(context, REQUEST_CODE, stop, flags));
    }
}
