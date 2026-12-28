package my.control.center;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XposedBridge;

/** Плееры: те же сеансы, что показывает системная шторка. По странице на каждый. */
final class Media {

    /** Один сеанс и то, что о нём нарисовано. */
    private final class Player extends MediaController.Callback {
        final MediaController controller;
        Painter.Track track; // null, пока приложение не сообщило, что играет

        Player(MediaController controller) {
            this.controller = controller;
            read(controller.getMetadata());
            controller.registerCallback(this, handler);
        }

        private void read(MediaMetadata data) {
            if (data == null) {
                track = null;
                return;
            }
            Painter.Track next = new Painter.Track();
            next.title = first(data, MediaMetadata.METADATA_KEY_TITLE,
                    MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            next.artist = first(data, MediaMetadata.METADATA_KEY_ARTIST,
                    MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
                    MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            next.art = picture(data);
            next.playing = isPlaying(controller.getPlaybackState());
            track = next.title == null ? null : next;
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            read(metadata);
            publish();
        }

        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            if (track == null) return;
            track.playing = isPlaying(state);
            publish();
        }

        @Override
        public void onSessionDestroyed() {
            update();
        }
    }

    private final MediaSessionManager manager;
    private final Painter painter;
    private final Runnable changed;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Player> players = new ArrayList<>(); // в порядке страниц
    private final List<Player> shown = new ArrayList<>();   // те, что с названием

    private final MediaSessionManager.OnActiveSessionsChangedListener sessions =
            list -> update();

    Media(Context context, Painter painter, Runnable changed) {
        manager = context.getSystemService(MediaSessionManager.class);
        this.painter = painter;
        this.changed = changed;
    }

    void start() {
        try {
            manager.addOnActiveSessionsChangedListener(sessions, null, handler);
            update();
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
        for (Player player : players) player.controller.unregisterCallback(player);
        players.clear();
        shown.clear();
    }

    /** Старые плееры остаются на своих местах, новые добавляются в конец. */
    private void update() {
        List<MediaController> active = new ArrayList<>(manager.getActiveSessions(null));
        boolean first = players.isEmpty();
        for (int i = players.size() - 1; i >= 0; i--) {
            Player player = players.get(i);
            if (!remove(active, player.controller.getSessionToken())) {
                player.controller.unregisterCallback(player);
                players.remove(i);
            }
        }
        for (MediaController controller : active) {
            Player player = new Player(controller);
            // при открытии впереди то, что сейчас играет
            if (first && player.track != null && player.track.playing) players.add(0, player);
            else players.add(player);
        }
        publish();
    }

    private static boolean remove(List<MediaController> list, MediaSession.Token token) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).getSessionToken().equals(token)) {
                list.remove(i);
                return true;
            }
        }
        return false;
    }

    private void publish() {
        Player current = at(Math.round(painter.page));
        shown.clear();
        for (Player player : players) {
            if (player.track != null) shown.add(player);
        }
        Painter.Track[] tracks = new Painter.Track[shown.size()];
        for (int i = 0; i < tracks.length; i++) tracks[i] = shown.get(i).track;
        painter.tracks = tracks;
        // пока листают, страницу не трогаем
        int index = shown.indexOf(current);
        if (!painter.paging && index >= 0) painter.page = index;
        painter.page = Math.max(0, Math.min(painter.page, tracks.length - 1));
        changed.run();
    }

    private Player at(int page) {
        return page >= 0 && page < shown.size() ? shown.get(page) : null;
    }

    private static boolean isPlaying(PlaybackState state) {
        return state != null && (state.getState() == PlaybackState.STATE_PLAYING
                || state.getState() == PlaybackState.STATE_BUFFERING);
    }

    private static Bitmap picture(MediaMetadata data) {
        Bitmap art = data.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (art == null) art = data.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (art == null) art = data.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        return art;
    }

    private static String first(MediaMetadata data, String... keys) {
        for (String key : keys) {
            CharSequence value = data.getText(key);
            if (value != null && value.length() > 0) return value.toString();
        }
        return null;
    }

    // кнопки управляют той страницей, которая сейчас видна

    void previous() {
        Player player = at(Math.round(painter.page));
        if (player != null) player.controller.getTransportControls().skipToPrevious();
    }

    void next() {
        Player player = at(Math.round(painter.page));
        if (player != null) player.controller.getTransportControls().skipToNext();
    }

    void playPause() {
        Player player = at(Math.round(painter.page));
        if (player == null) return;
        if (player.track.playing) player.controller.getTransportControls().pause();
        else player.controller.getTransportControls().play();
        player.track.playing = !player.track.playing; // сеанс подтвердит чуть позже
    }
}
