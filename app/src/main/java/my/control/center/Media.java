package my.control.center;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;

import de.robv.android.xposed.XposedBridge;

/** То, что сейчас играет: тот же сеанс, что показывает системный плеер. */
final class Media {

    private final MediaSessionManager manager;
    private final Painter painter;
    private final Runnable changed;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaController player;

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            read();
        }

        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            read();
        }

        @Override
        public void onSessionDestroyed() {
            pick();
        }
    };

    private final MediaSessionManager.OnActiveSessionsChangedListener sessions =
            list -> pick();

    Media(Context context, Painter painter, Runnable changed) {
        manager = context.getSystemService(MediaSessionManager.class);
        this.painter = painter;
        this.changed = changed;
    }

    void start() {
        try {
            manager.addOnActiveSessionsChangedListener(sessions, null, handler);
            pick();
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    void stop() {
        try {
            manager.removeOnActiveSessionsChangedListener(sessions);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
        follow(null);
    }

    /** Играющий сеанс, а если все на паузе, первый, у которого есть название. */
    private void pick() {
        MediaController best = null;
        for (MediaController controller : manager.getActiveSessions(null)) {
            if (controller.getMetadata() == null) continue;
            if (isPlaying(controller)) {
                best = controller;
                break;
            }
            if (best == null) best = controller;
        }
        follow(best);
        read();
    }

    private void follow(MediaController next) {
        if (player != null) player.unregisterCallback(callback);
        player = next;
        if (player != null) player.registerCallback(callback, handler);
    }

    private static boolean isPlaying(MediaController controller) {
        PlaybackState state = controller.getPlaybackState();
        return state != null && (state.getState() == PlaybackState.STATE_PLAYING
                || state.getState() == PlaybackState.STATE_BUFFERING);
    }

    private void read() {
        MediaMetadata data = player == null ? null : player.getMetadata();
        painter.playing = player != null && isPlaying(player);
        painter.trackTitle = data == null ? null : first(data,
                MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        painter.trackArtist = data == null ? null : first(data,
                MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
                MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        painter.art = null;
        if (data != null) {
            painter.art = data.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (painter.art == null) painter.art = data.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (painter.art == null) {
                painter.art = data.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            }
        }
        changed.run();
    }

    private static String first(MediaMetadata data, String... keys) {
        for (String key : keys) {
            CharSequence value = data.getText(key);
            if (value != null && value.length() > 0) return value.toString();
        }
        return null;
    }

    void previous() {
        if (player != null) player.getTransportControls().skipToPrevious();
    }

    void next() {
        if (player != null) player.getTransportControls().skipToNext();
    }

    void playPause() {
        if (player == null) return;
        if (painter.playing) player.getTransportControls().pause();
        else player.getTransportControls().play();
        painter.playing = !painter.playing; // сеанс подтвердит чуть позже
    }
}
