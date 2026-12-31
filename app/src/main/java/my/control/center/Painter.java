package my.control.center;

import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import java.util.HashMap;
import java.util.Map;

/**
 * Рисует центр управления. Все координаты в «пунктах» макета 393x852 (как на iPhone),
 * масштаб под экран задаёт ControlCenterView.
 */
final class Painter {

    static final float WIDTH = 393;
    static final float HEIGHT = 852;

    private static final float LEFT = 38;
    private static final float TOP = 130;
    private static final float CELL = 68;
    private static final float STEP = 83; // ячейка + промежуток 15

    private static final int TILE = 0x59000000;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GREY = 0x99FFFFFF;
    private static final int LIGHT = 0xE8FFFFFF;
    private static final int OFF = 0x2EFFFFFF;
    private static final int BLUE = 0xFF0A6CFF;
    private static final int GREEN = 0xFF30C755;
    private static final int RED = 0xFFF0444C;
    private static final int ORANGE = 0xFFFF9500;

    /** Нижняя правая четверть плитки подключений: по нажатию на неё плитка разворачивается. */
    static final RectF CLUSTER = new RectF(LEFT + 75, TOP + 75, LEFT + 151, TOP + 151);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF layer = new RectF();
    private final Map<String, Fade> fades = new HashMap<>();
    private static final int FADE_MS = 300;

    // ---- поворот: макет делится на два квадрата 4x4 (ряды 0-3 и всё ниже) ----

    static final float HALF = 4 * STEP - 15; // сторона квадрата
    static final float LAND_WIDTH = 852, LAND_HEIGHT = 393;

    boolean landscape;
    float viewW = WIDTH, viewH = HEIGHT; // размер экрана в пунктах
    // где сейчас каждая половина: центр, поворот и масштаб (меняются во время анимации)
    // 0 и 1 — половины, дальше «+» и кнопка питания: они тоже переезжают и крутятся
    static final int PLUS_PART = 2, POWER_PART = 3, PARTS = 4;
    final float[] halfX = {homeX(0), homeX(1), homeX(2), homeX(3)};
    final float[] halfY = {homeY(0), homeY(1), homeY(2), homeY(3)};
    float angle;
    float halfScale = 1;
    float settled = 1; // 0..1: конец поворота

    /** Центр половины в книжном макете. */
    static float homeX(int part) {
        return part == PLUS_PART ? 45 : part == POWER_PART ? 348 : LEFT + HALF / 2;
    }

    static float homeY(int part) {
        return part >= PLUS_PART ? 38 : TOP + part * 4 * STEP + HALF / 2;
    }

    /**
     * Где половине место на экране. Они остаются там же физически, поэтому при повороте
     * вправо верхняя оказывается справа.
     */
    static float restX(int half, int rotation) {
        if (rotation % 2 == 0) return homeX(half);
        // верхние углы после поворота оказываются у бокового края
        if (half >= PLUS_PART) {
            return rotation == 1 ? homeY(half) : LAND_WIDTH - homeY(half);
        }
        boolean left = (half == 0) == (rotation == 1);
        return LAND_WIDTH / 2 + (left ? -1 : 1) * (HALF + 15) / 2;
    }

    static float restY(int half, int rotation) {
        if (rotation % 2 == 0) return homeY(half);
        if (half >= PLUS_PART) {
            return rotation == 1 ? WIDTH - homeX(half) : homeX(half);
        }
        return 208;
    }

    private void placeHalf(Canvas canvas, int half) {
        canvas.translate(halfX[half], halfY[half]);
        canvas.rotate(angle);
        canvas.scale(halfScale, halfScale);
        canvas.translate(-homeX(half), -homeY(half));
    }

    // развёрнутая плитка в альбомной ориентации целиком переезжает в центр экрана
    private float panelScale = 1, panelX, panelY;

    /** Переход от места своей половины (e = 0) к центру экрана (e = 1). */
    private void placePanel(Canvas canvas, int half, float e, float top, float bottom) {
        if (e <= 0) {
            placeHalf(canvas, half);
            return;
        }
        float fit = landscape ? Math.min(1, (viewH - 24) / (bottom - top)) : 1;
        float toX = landscape ? viewW / 2 - fit * WIDTH / 2 : 0;
        float toY = landscape ? viewH / 2 - fit * (top + bottom) / 2 : 0;
        float t = clamp(e);
        float scale = lerp(1, fit, t);
        float x = lerp(halfX[half] - homeX(half), toX, t);
        float y = lerp(halfY[half] - homeY(half), toY, t);
        canvas.translate(x, y);
        canvas.scale(scale, scale);
        if (t == 1) { // чтобы нажатия попадали туда, где нарисовано
            panelScale = scale;
            panelX = x;
            panelY = y;
        }
    }

    /** Точка экрана в координатах книжного макета. panel: развёрнута плитка. */
    float[] toLayout(float x, float y, boolean panel) {
        if (!landscape) return new float[] {x, y};
        if (panel) {
            return new float[] {(x - panelX) / panelScale, (y - panelY) / panelScale};
        }
        for (int i = 0; i < 2; i++) {
            float dx = x - halfX[i], dy = y - halfY[i];
            if (Math.abs(dx) <= HALF / 2 + 7 && Math.abs(dy) <= HALF / 2 + 7) {
                return new float[] {homeX(i) + dx, homeY(i) + dy};
            }
        }
        // мимо половин: ниже строки статуса это пустое место
        return new float[] {-1000, y > 60 ? 1000 : 0};
    }

    long now;          // время кадра, задаёт ControlCenterView
    boolean animating; // цвет ещё меняется, нужен следующий кадр

    // ползунки
    static final int BRIGHTNESS = 0, VOLUME = 1;
    static final float SLIDER_HEIGHT = 2 * STEP - 15;
    final float[] sliders = {0.5f, 0.5f};
    int dragged = -1; // какой ползунок сейчас тянут

    // состояние кадра
    float open;    // 0..1: насколько вытянута шторка
    float content; // 0..1: появление плиток
    float expand;  // 0..1: разворот плитки подключений
    float vpnExpand; // 0..1: разворот плитки VPN
    float stretch; // дотягивание за крайнее положение
    float recExpand; // 0..1: разворот окна записи экрана
    float privacyExpand; // 0..1: разворот списка «Конфиденциальность»
    float mixExpand;     // 0..1: разворот ползунка громкости в микшер
    float volumePress;   // 0..1: ползунок громкости растёт, пока его держат
    // вызов, рингтон, уведомления, будильник; медиа берётся из обычного ползунка
    final float[] mixLevels = {0.5f, 0.5f, 0.5f, 0.5f};
    int mixDragged = -1; // какой ползунок микшера сейчас тянут
    float torchExpand; // 0..1: разворот плитки фонарика
    float torchPress;  // 0..1: плитка фонарика растёт, пока её держат
    final float[] torchLevel = new float[2]; // основная и фронтальная, 0 — выключена
    int torchMode;
    boolean torchFront, torchDimmable;
    int torchDragged = -1; // какой ползунок яркости под пальцем

    // настройки записи, в порядке строк окна
    static final int REC_AUDIO = 0, REC_TAPS = 1, REC_DOT = 2, REC_LOW = 3, REC_LONG = 4,
            REC_SKIP = 5, REC_HEVC = 6;
    static final int REC_START = 100, REC_CANCEL = 101; // кнопки окна
    final boolean[] recOptions = new boolean[7];
    int recSource; // 0 — устройство, 1 — микрофон, 2 — оба
    private static final float REC_TOP = 172, REC_ROW = 58;
    private static final RectF REC_START_AT = new RectF(LEFT, 598, LEFT + 317, 654);
    private static final RectF REC_CANCEL_AT = new RectF(LEFT, 668, LEFT + 317, 724);

    // строки списка: приложения VPN или устройства вывода
    String[] listNames = new String[0];
    Drawable[] listImages;      // значки приложений
    String[] listIcons;         // или значки из Icons
    int listSelected = -1;
    boolean listIsOutputs;

    float powerSize;  // 0..1: круг под кнопкой питания растёт при нажатии
    float powerAlpha;

    // переключатели в плитке подключений, в порядке показа
    static final int WIFI = 0, DATA = 1, BLUETOOTH = 2, GPS = 3, HOTSPOT = 4, AIRPLANE = 5;
    static final int VPN = 6, DND = 7, TORCH = 8, SAVER = 9; // отдельные плитки
    static final int MAX_APPS = 7;
    private static final float ROW_TOP = 180;   // первая строка развёрнутой плитки
    private static final float ROW_STEP = 80;

    /** Кнопка питания: по этой области ловится удержание. */
    static final RectF POWER = new RectF(318, 8, 378, 68);

    // строка статуса, значения заполняет StatusReader
    int[] sims = {};  // уровень сигнала 0..4 для каждой SIM
    String carrier = "";
    int wifi = -1;    // -1: не подключён, иначе 1..3
    int battery = 100;
    boolean charging;
    boolean airplane;
    boolean wifiOn;
    boolean dataOn;
    String wifiName = "";
    int ringer = 2;   // 0 без звука, 1 вибрация, 2 звук
    boolean location;
    boolean vpn;
    boolean bluetooth;
    boolean hotspot;
    boolean dnd;
    boolean torch;
    boolean recording; // запись экрана
    boolean saver;    // энергосбережение
    boolean silent;
    boolean alarm;

    void draw(Canvas canvas) {
        drawContent(canvas);
        drawPrivacy(canvas);
    }

    /** Всё, кроме индикатора: за его раскрытым списком это размывается. */
    void drawContent(Canvas canvas) {
        drawStatus(canvas);
        if (content > 0) drawTiles(canvas);
        drawConnectivity(canvas);
        drawVpnPanel(canvas);
        drawRecordPanel(canvas);
        drawMixer(canvas);
        drawTorch(canvas);
    }

    // ---- фонарик ----

    static final float TORCH_HEIGHT = 310;
    private static final float TORCH_WIDTH = 108, TORCH_TOP = 208;
    private static final float[] TORCH_LEFT = {62, 223};
    private static final float TORCH_BUTTON_Y = 624;
    private static final String[] TORCH_NAMES = {"Основной", "Фронтальный", "360°"};
    private static final String[] TORCH_ICONS = {"torch", "front", "around"};

    /** Где на ползунке яркости кончается обычная часть и начинается красная зона. */
    static final float TORCH_SPLIT = 0.7f;

    /**
     * Ступень драйвера (0..15) для положения ползунка. У основной вспышки 4 — штатная, выше
     * красная зона; у фронтальной красной зоны нет, все ступени идут равномерно.
     */
    static int torchStep(int which, float value) {
        if (which != 0) return Math.max(0, Math.min(15, (int) (value * 16)));
        if (value <= TORCH_SPLIT + 0.001f) return Math.min(4, (int) (value / TORCH_SPLIT * 5));
        return 5 + Math.min(10, (int) ((value - TORCH_SPLIT) / (1 - TORCH_SPLIT) * 11));
    }

    /** Ползунок под пальцем: 0 — основная вспышка, 1 — фронтальная, -1 — никакой. */
    static int torchSliderAt(float x, float y) {
        if (y < TORCH_TOP || y > TORCH_TOP + TORCH_HEIGHT) return -1;
        for (int i = 0; i < 2; i++) {
            if (x >= TORCH_LEFT[i] && x <= TORCH_LEFT[i] + TORCH_WIDTH) return i;
        }
        return -1;
    }

    static int torchButtonAt(float x, float y) {
        for (int i = 0; i < 3; i++) {
            if (Math.hypot(x - MIX_BUTTON_X[i], y - TORCH_BUTTON_Y) <= CELL / 2) return i;
        }
        return -1;
    }

    private void drawTorchSlider(Canvas canvas, int i, float e, float fromX, float fromY,
                                 float alpha, float caption) {
        float t = clamp(e);
        boolean missing = i != 0 && !torchFront;
        float level = fade("torchLevel" + i, torchLevel[i], torchDragged == i ? 0 : 220);
        boolean burns = torchLevel[i] >= 0.01f;
        float middle = TORCH_LEFT[i] + TORCH_WIDTH / 2;
        if (missing) alpha *= 0.4f;

        float press = 1 + 0.12f * torchPress * (1 - t);
        float left = lerp(fromX, TORCH_LEFT[i], e);
        float top = lerp(fromY, TORCH_TOP, e);
        float width = lerp(CELL, TORCH_WIDTH, e);
        float height = lerp(CELL, TORCH_HEIGHT, e);
        float radius = lerp(CELL / 2, 40, t);
        // свёрнутая кнопка залита целиком, развёрнутый ползунок — по яркости
        float filled = lerp(torch ? 1 : 0, level, t);

        canvas.save();
        canvas.scale(press, press, left + width / 2, top + height / 2);
        begin(canvas, left, top, left + width, top + height, alpha);
        round(canvas, left, top, left + width, top + height, radius, TILE);
        canvas.save();
        rect.set(left, top, left + width, top + height);
        mixClip.reset();
        mixClip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.clipPath(mixClip);
        canvas.clipRect(left, top + height * (1 - filled), left + width, top + height);
        round(canvas, left, top, left + width, top + height, 0, LIGHT);
        canvas.restore();
        float red = torchDimmable && i == 0 ? clamp(t * 2 - 1) : 0; // красная зона сверху
        if (red > 0) {
            float edge = top + height * (1 - TORCH_SPLIT);
            canvas.save();
            canvas.clipPath(mixClip);
            canvas.clipRect(left, top, left + width, edge);
            round(canvas, left, top, left + width, edge, 0, fade(RED, 0.3f * red));
            canvas.clipRect(left, top + height * (1 - filled), left + width, edge);
            round(canvas, left, top, left + width, edge, 0, fade(RED, red));
            canvas.restore();
        }
        canvas.restore();
        canvas.restore();

        // значок: из середины кнопки наверх, над своим ползунком
        float cx = lerp(fromX + CELL / 2, middle, e);
        float cy = lerp(fromY + CELL / 2, 158, e);
        begin(canvas, cx - 60, cy - 60, cx + 60, cy + 40, alpha);
        if (i == 0) {
            Icons.draw(canvas, "torch", cx, cy, lerp(30, 44, t),
                    blend(torch ? BLUE : WHITE, WHITE, t));
            float light = clamp(t * 2 - 1) * clamp(level * 6);
            if (light > 0) { // три луча, тем длиннее, чем ярче
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeWidth(3.5f);
                paint.setColor(fade(WHITE, light));
                for (int ray = -1; ray <= 1; ray++) {
                    double angle = Math.toRadians(-90 + ray * 22);
                    float dx = (float) Math.cos(angle), dy = (float) Math.sin(angle);
                    float from = 35, to = from + 3 + 13 * level * (ray == 0 ? 1 : 0.75f);
                    canvas.drawLine(cx + dx * from, cy + 4 + dy * from, cx + dx * to,
                            cy + 4 + dy * to, paint);
                }
                paint.setStrokeCap(Paint.Cap.BUTT);
                paint.setStyle(Paint.Style.FILL);
            }
        } else { // то же солнце, что у яркости экрана, только крупнее и белое
            float size = lerp(1.2f, 1.9f, t);
            canvas.save();
            canvas.scale(size, size, cx, cy);
            // выключенная — просто кружок, лучи проявляются с 3%
            float rays = fade("frontRays", torchLevel[i] >= 0.02f ? 1 : 0, 250);
            drawSun(canvas, cx, cy, level, WHITE, rays);
            canvas.restore();
        }
        canvas.restore();

        if (caption > 0) {
            String value = !burns ? "Выкл."
                    : !torchDimmable ? "Вкл."
                    : i != 0 ? Math.max(1, Math.round(torchLevel[i] * 100)) + "%"
                    : torchLevel[i] <= TORCH_SPLIT + 0.001f
                            ? (torchStep(i, torchLevel[i]) + 1) * 20 + "%"
                    : torchStep(i, torchLevel[i]) == 15 ? "Максимум" : "Усиленная";
            text(canvas, value, middle, TORCH_TOP + TORCH_HEIGHT + 32 - 6 * caption, 17,
                    fade(WHITE, caption), Paint.Align.CENTER, true);
        }
    }

    /**
     * Кнопка фонарика вырастает в два больших ползунка (основная и фронтальная вспышки),
     * значки взлетают над ними и начинают светить, кнопки режимов поднимаются снизу.
     */
    private void drawTorch(Canvas canvas) {
        float e = torchExpand;
        if (e <= 0) return;
        float t = clamp(e);
        float fromX = x(2), fromY = TOP + 4 * STEP;
        float caption = clamp(t * 2.5f - 1.4f);

        canvas.save();
        placePanel(canvas, 1, e, 100, 760);
        float alpha = rowAlpha(4);
        // фронтальный выезжает из-под основного, поэтому рисуется первым
        for (int i = 1; i >= 0; i--) {
            drawTorchSlider(canvas, i, e, fromX, fromY,
                    i == 0 ? alpha : alpha * clamp(t * 2 - 0.4f), caption);
        }

        for (int i = 0; i < 3; i++) {
            float own = later(e, 0.18f + i * 0.08f);
            float shown = clamp(own * 2);
            if (shown <= 0) continue;
            boolean missing = i != 0 && !torchFront;
            boolean chosen = torch && torchMode == i;
            float bx = lerp(WIDTH / 2, MIX_BUTTON_X[i], 0.6f + 0.4f * own);
            float by = TORCH_BUTTON_Y + 80 * (1 - own);
            float scale = 0.5f + 0.5f * own;
            canvas.save();
            canvas.scale(scale, scale, bx, by);
            begin(canvas, bx - 60, by - 40, bx + 60, by + 72, shown * (missing ? 0.4f : 1));
            circle(canvas, bx, by, CELL / 2, color("tb" + i, chosen ? LIGHT : TILE));
            Icons.draw(canvas, TORCH_ICONS[i], bx, by, 32,
                    color("tf" + i, chosen ? BLUE : WHITE));
            float label = clamp(own * 2.5f - 1.4f);
            if (label > 0) {
                text(canvas, TORCH_NAMES[i], bx, by + 61, 13, fade(WHITE, label),
                        Paint.Align.CENTER, true);
            }
            canvas.restore();
            canvas.restore();
        }
        if (!torchFront && caption > 0) {
            text(canvas, "Фронтальная вспышка недоступна", WIDTH / 2, 730, 12,
                    fade(GREY, caption), Paint.Align.CENTER, false);
        }
        canvas.restore();
    }

    private static int blend(int from, int to, float t) {
        int result = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int a = from >>> shift & 0xFF, b = to >>> shift & 0xFF;
            result |= Math.round(a + (b - a) * t) << shift;
        }
        return result;
    }

    // ---- микшер громкости ----

    private static final String[] MIX_NAMES = {"Медиа", "Вызов", "Звонок", "Уведомления",
            "Будильник"};
    private static final String[] MIX_ICONS = {"music", "call", "ringtone", "bell", "alarm"};
    // левый верхний угол каждого ползунка: сверху три, ниже два
    private static final float[][] MIX_AT = {
            {46.5f, 118}, {156.5f, 118}, {266.5f, 118}, {101.5f, 410}, {211.5f, 410}};
    private static final float MIX_WIDTH = 80, MIX_HEIGHT = Painter.MIX_SLIDER_HEIGHT;
    private static final float[] MIX_BUTTON_X = {86.5f, 196.5f, 306.5f};
    private static final float MIX_BUTTON_Y = 710;
    private static final String[] RINGER_NAMES = {"Без звука", "Вибрация", "Звук"};

    private final Path mixClip = new Path();

    static final int MIX_RINGER = 0, MIX_DND = 1, MIX_SETTINGS = 2;
    static final float MIX_SLIDER_HEIGHT = 210;

    /** Ползунок микшера под пальцем (0 — медиа) или -1. */
    static int mixSliderAt(float x, float y) {
        for (int i = 0; i < MIX_AT.length; i++) {
            float[] at = MIX_AT[i];
            if (x >= at[0] && x <= at[0] + MIX_WIDTH && y >= at[1] && y <= at[1] + MIX_HEIGHT) {
                return i;
            }
        }
        return -1;
    }

    static int mixButtonAt(float x, float y) {
        for (int i = 0; i < MIX_BUTTON_X.length; i++) {
            if (Math.hypot(x - MIX_BUTTON_X[i], y - MIX_BUTTON_Y) <= CELL / 2) return i;
        }
        return -1;
    }

    /** Своя доля общего хода для элемента, начинающего с задержкой. */
    private static float later(float e, float delay) {
        return Math.max(0, (e - delay) / (1 - delay));
    }

    /**
     * Плитка громкости перелетает на место ползунка «Медиа», остальные вырастают
     * из неё по очереди, кнопки поднимаются снизу.
     */
    private void drawMixer(Canvas canvas) {
        float e = mixExpand;
        if (e <= 0) return;
        float fromX = x(3), fromY = TOP + 2 * STEP;

        canvas.save();
        placePanel(canvas, 0, e, 70, 778);
        // сначала дальние, чтобы «Медиа» летел поверх остальных
        for (int i = 4; i >= 0; i--) {
            // «Медиа» летит из плитки, остальные проступают уже на своих местах: так они
            // не наползают друг на друга
            float t = i == 0 ? e : later(e, 0.14f + i * 0.06f);
            float alpha = i == 0 ? rowAlpha(2) : clamp(t * 1.5f);
            if (alpha <= 0) continue;
            float left = i == 0 ? lerp(fromX, MIX_AT[i][0], t) : MIX_AT[i][0];
            float top = i == 0 ? lerp(fromY, MIX_AT[i][1], t) : MIX_AT[i][1];
            float width = i == 0 ? lerp(CELL, MIX_WIDTH, t) : MIX_WIDTH;
            float height = i == 0 ? lerp(SLIDER_HEIGHT, MIX_HEIGHT, t) : MIX_HEIGHT;
            // подхватывает увеличение от удержания и плавно его снимает
            float press = i == 0 ? 1 + 0.07f * volumePress * (1 - clamp(e)) : 1;
            float value = fade("mix" + i, i == 0 ? clamp(sliders[VOLUME]) : mixLevels[i - 1],
                    mixDragged == i ? 0 : 200);
            float cx = left + width / 2;
            float radius = lerp(24, 30, clamp(t));

            canvas.save();
            canvas.scale(press, press, cx, top + height / 2);
            if (i > 0) { // чуть расходятся от середины и подрастают
                canvas.translate((WIDTH / 2 - cx) * 0.18f * (1 - t),
                        (430 - top - height / 2) * 0.12f * (1 - t));
                float grow = 0.55f + 0.45f * t;
                canvas.scale(grow, grow, cx, top + height / 2);
            }
            begin(canvas, left, top - 40, left + width, top + height + 38, alpha);
            round(canvas, left, top, left + width, top + height, radius, TILE);
            canvas.save();
            rect.set(left, top, left + width, top + height);
            mixClip.reset();
            mixClip.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.clipPath(mixClip);
            canvas.clipRect(left, top + height * (1 - value), left + width, top + height);
            round(canvas, left, top, left + width, top + height, 0, LIGHT);
            canvas.restore();

            // значок над ползунком; у «Медиа» он улетает туда из самого ползунка
            float icon = i == 0 ? clamp(t) : 1;
            float iconY = lerp(top + height - 34, top - 20, icon);
            if (i == 0 && t < 0.6f) {
                begin(canvas, cx - 20, iconY - 18, cx + 20, iconY + 18, 1 - clamp(t * 1.7f));
                drawSpeaker(canvas, cx, iconY, value);
                canvas.restore();
            }
            float white = i == 0 ? clamp(t * 2 - 0.5f) : clamp(t * 2.5f - 1);
            if (white > 0) {
                Icons.draw(canvas, MIX_ICONS[i], cx, iconY, 16 + 10 * white, fade(WHITE, white));
            }
            float label = clamp(t * 2.5f - 1.4f);
            if (label > 0) {
                text(canvas, MIX_NAMES[i], cx, top + height + 29 - 6 * label, 13,
                        fade(WHITE, label), Paint.Align.CENTER, true);
            }
            canvas.restore();
            canvas.restore();
        }

        for (int i = 0; i < 3; i++) {
            float t = later(e, 0.22f + i * 0.07f);
            float alpha = clamp(t * 2);
            if (alpha <= 0) continue;
            float cx = lerp(WIDTH / 2, MIX_BUTTON_X[i], 0.6f + 0.4f * t);
            float cy = MIX_BUTTON_Y + 70 * (1 - t);
            float scale = 0.5f + 0.5f * t;
            canvas.save();
            canvas.scale(scale, scale, cx, cy);
            begin(canvas, cx - 60, cy - 40, cx + 60, cy + 72, alpha);
            // первые две выглядят и переключаются так же, как плитки в центре управления
            String icon = "settings", name = "Настройки";
            int back = TILE, front = WHITE;
            if (i == MIX_RINGER) {
                icon = ringer == 0 ? "silent" : ringer == 1 ? "vibration" : "bell";
                name = RINGER_NAMES[Math.max(0, Math.min(ringer, 2))];
                if (ringer != 2) {
                    back = LIGHT;
                    front = RED;
                }
            } else if (i == MIX_DND) {
                icon = "moon";
                name = "Не беспокоить";
                if (dnd) {
                    back = LIGHT;
                    front = BLUE;
                }
            }
            circle(canvas, cx, cy, CELL / 2, color("mb" + i, back));
            Icons.draw(canvas, icon, cx, cy, 30, color("mf" + i, front));
            float label = clamp(t * 2.5f - 1.4f);
            if (label > 0) {
                text(canvas, name, cx, cy + 61, 12, fade(WHITE, label),
                        Paint.Align.CENTER, true);
            }
            canvas.restore();
            canvas.restore();
        }
        canvas.restore();
    }

    // ---- камера, микрофон, геолокация ----

    static final int CAMERA = 0, MICROPHONE = 1, LOCATION = 2;
    static final int MAX_ACCESSES = 7;

    static final class Access {
        String app;
        Drawable icon;
        int type;
        boolean active; // прямо сейчас, а не только что
    }

    private static final String[] ACCESS_NAMES = {"Камера", "Микрофон", "Геолокация"};
    private static final String[] ACCESS_ICONS = {"camera", "mic", "location"};
    private static final int[] ACCESS_COLORS = {GREEN, ORANGE, BLUE};

    Access[] accesses = new Access[0];
    private final RectF pill = new RectF(); // где сейчас значок, в координатах холста

    boolean onPill(float x, float y) {
        return accesses.length > 0 && x >= pill.left - 12 && x <= pill.right + 12
                && y >= pill.top - 8 && y <= pill.bottom + 8;
    }

    private static void accessIcon(Canvas canvas, int type, float cx, float cy, float radius,
            Paint paint) {
        paint.setColor(ACCESS_COLORS[type]);
        canvas.drawCircle(cx, cy, radius, paint);
        Icons.draw(canvas, ACCESS_ICONS[type], cx, cy, radius * 1.3f, WHITE);
    }

    /**
     * Значок сверху по центру, а при развороте список: цветные кружки перелетают
     * из значка в свои строки, остальное проявляется.
     */
    void drawPrivacy(Canvas canvas) {
        float shown = fade("pill", accesses.length > 0 ? 1 : 0, 250);
        if (accesses.length == 0) return;
        float e = privacyExpand;
        float other = Math.max(Math.max(Math.max(expand, vpnExpand), recExpand),
                Math.max(mixExpand, torchExpand));
        float alpha = shown * content * settled * (1 - clamp(other * 2));
        if (alpha <= 0) return;

        float middle = landscape ? LAND_WIDTH / 2 : WIDTH / 2;
        float y = landscape ? 31 : 70 - 16 * (1 - content) + stretch * 0.15f;

        // какие виды доступа есть, по кружку на каждый
        int[] place = {-1, -1, -1};
        int types = 0;
        for (int type = 0; type < 3; type++) {
            for (Access access : accesses) {
                if (access.type == type) {
                    place[type] = types++;
                    break;
                }
            }
        }
        int more = 0;
        for (int i = 1; i < accesses.length; i++) {
            boolean seen = false;
            for (int j = 0; j < i; j++) seen |= accesses[j].app.equals(accesses[i].app);
            if (!seen) more++;
        }
        String tail = more > 0 ? " и ещё " + more : "";
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        String label = fit(accesses[0].app, 130, 14) + tail;
        paint.setTextSize(14);
        float circles = 19 + (types - 1) * 14;
        float width = circles + 9 + paint.measureText(label) + 20;
        float left = middle - width / 2;
        pill.set(left, y - 11, left + width, y + 11);

        // подпись значка гаснет первой
        float closed = alpha * (1 - clamp(e * 2.5f));
        if (closed > 0) {
            begin(canvas, pill.left, pill.top, pill.right, pill.bottom, closed);
            text(canvas, label, left + circles + 9, y + 5, 14, WHITE, Paint.Align.LEFT, true);
            Icons.draw(canvas, "chevron", left + width - 6, y, 18, GREY);
            canvas.restore();
        }

        float shiftX = landscape ? (LAND_WIDTH - WIDTH) / 2 : 0;
        float open = clamp(e * 1.8f - 0.5f) * alpha;
        if (open > 0) {
            canvas.save();
            float grow = 0.9f + 0.1f * clamp(e);
            canvas.scale(grow, grow, middle, 120);
            canvas.translate(shiftX, 0);
            begin(canvas, 0, 70, WIDTH, 150 + accesses.length * 36, open);
            Icons.draw(canvas, "hand", 43, 91, 18, WHITE);
            text(canvas, "Конфиденциальность", 59, 97, 17, WHITE, Paint.Align.LEFT, true);
            round(canvas, 33, 111, WIDTH - 33, 112, 0.5f, 0x55FFFFFF);
            for (int i = 0; i < accesses.length; i++) {
                Access access = accesses[i];
                float row = 137 + i * 36;
                if (access.icon != null) {
                    canvas.save();
                    canvas.translate(33, row - 11);
                    canvas.scale(22 / 144f, 22 / 144f);
                    access.icon.setBounds(0, 0, 144, 144);
                    access.icon.draw(canvas);
                    canvas.restore();
                }
                paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                text(canvas, fit(access.app, 120, 15), 62, row + 5, 15, WHITE,
                        Paint.Align.LEFT, true);
                String what = ACCESS_NAMES[access.type] + (access.active ? "" : ", недавно");
                text(canvas, what, 212, row + 5, 13, GREY, Paint.Align.LEFT, false);
            }
            canvas.restore();
            canvas.restore();
        }

        // кружки: из значка в строки
        float t = clamp(e);
        begin(canvas, 0, 40, viewW, 150 + accesses.length * 36, alpha);
        for (int i = accesses.length - 1; i >= 0; i--) {
            int type = accesses[i].type;
            boolean first = true; // в свёрнутом значке кружок один на вид
            for (int j = 0; j < i; j++) first &= accesses[j].type != type;
            if (!first && e <= 0) continue;
            float fromX = left + 9.5f + place[type] * 14;
            accessIcon(canvas, type, lerp(fromX, shiftX + 196, t), lerp(y, 137 + i * 36, t), 10,
                    paint);
        }
        canvas.restore();
    }

    /** Насколько развёрнута любая из плиток: остальное в это время прячется. */
    float unfolded() {
        return Math.max(Math.max(Math.max(expand, vpnExpand), recExpand),
                Math.max(mixExpand, torchExpand));
    }

    /** Строка оператора и батареи выезжает с места статус-бара. */
    private void drawStatus(Canvas canvas) {
        float alpha = clamp(open * 2 - 0.6f) * (1 - clamp(unfolded() * 2))
                * (1 - clamp(privacyExpand * 2));
        if (alpha <= 0) return;
        float y = landscape ? -10 + 41 * Math.min(open, 1)
                : 38 + 63 * Math.min(open, 1) + stretch * 0.15f;
        // в альбомной края строки совпадают с краями половин
        float edge = HALF + 15 / 2f;
        float shiftLeft = landscape ? LAND_WIDTH / 2 - edge - LEFT : 0;
        float shiftRight = landscape ? LAND_WIDTH / 2 + edge - LEFT - 317 : 0;
        begin(canvas, 0, y - 20, viewW, y + 20, alpha * settled);
        // справа только батарея с процентами
        canvas.save();
        canvas.translate(shiftRight, 0);
        drawBattery(canvas, y);
        text(canvas, battery + "%", 322, y + 5, 14, WHITE, Paint.Align.RIGHT, true);
        float end = 322 - paint.measureText(battery + "%") - 8;
        canvas.restore();
        canvas.save();
        canvas.translate(shiftLeft, 0);

        // всё остальное слева: сигнал (или самолётик), оператор, Wi-Fi, значки режимов
        float x = 42;
        String[] modes = {vpn ? "key" : null, location ? "location" : null,
                bluetooth ? "bt" : null, hotspot ? "link" : null, dnd ? "moon" : null,
                silent ? "silent" : null, alarm ? "alarm" : null};
        float taken = wifi < 0 ? 0 : 24;
        for (String icon : modes) {
            if (icon != null) taken += 17;
        }
        if (airplane) {
            Icons.draw(canvas, "plane", x + 9, y, 18, WHITE);
            x += 23;
        } else {
            for (int level : sims) {
                drawSignal(canvas, x, y, level);
                x += 22;
            }
            // название оператора занимает только то место, что осталось от значков
            String name = fit(carrier, end - x - taken - 5, 14);
            text(canvas, name, x, y + 5, 14, WHITE, Paint.Align.LEFT, true);
            if (!name.isEmpty()) x += paint.measureText(name) + 5;
        }
        if (wifi >= 0) {
            drawWifi(canvas, x + 12, y);
            x += 24;
        }
        for (String icon : modes) {
            if (icon == null) continue;
            Icons.draw(canvas, icon, x + 10, y, 15, WHITE);
            x += 17;
        }
        canvas.restore();
        canvas.restore();
    }

    private String fit(String name, float width, float size) {
        paint.setTextSize(size);
        if (name.isEmpty() || paint.measureText(name) <= width) return name;
        int length = name.length();
        while (length > 0 && paint.measureText(name.substring(0, length) + "…") > width) {
            length--;
        }
        return length == 0 ? "" : name.substring(0, length) + "…";
    }

    private void drawSignal(Canvas canvas, float x, float y, int level) {
        for (int i = 0; i < 4; i++) {
            float left = x + i * 4.6f;
            round(canvas, left, y + 2 - i * 2.6f, left + 3.2f, y + 6, 1,
                    i < level ? WHITE : 0x55FFFFFF);
        }
    }

    private void drawWifi(Canvas canvas, float cx, float y) {
        float bottom = y + 6;
        paint.setColor(WHITE);
        rect.set(cx - 4.2f, bottom - 4.2f, cx + 4.2f, bottom + 4.2f);
        canvas.drawArc(rect, 225, 90, true, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.5f);
        for (int i = 2; i <= 3; i++) {
            float r = 4 * i - 1;
            rect.set(cx - r, bottom - r, cx + r, bottom + r);
            paint.setColor(i <= wifi ? WHITE : 0x55FFFFFF);
            canvas.drawArc(rect, 225, 90, false, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawBattery(Canvas canvas, float y) {
        round(canvas, 327, y - 6, 352, y + 6, 4, 0x66FFFFFF);
        round(canvas, 328.5f, y - 4.5f, 328.5f + 22 * battery / 100f, y + 4.5f, 2.5f,
                charging ? GREEN : WHITE);
        round(canvas, 353, y - 2, 355, y + 2, 1, 0x66FFFFFF);
        if (charging) {
            Icons.draw(canvas, "bolt", 339.5f, y, 17, 0x66000000);
            Icons.draw(canvas, "bolt", 339.5f, y, 14, WHITE);
        }
    }

    private void drawTiles(Canvas canvas) {
        // «+» и выключение
        float corner = content * (1 - clamp(unfolded() * 2)) * (1 - clamp(privacyExpand * 2));
        if (corner > 0) {
            canvas.save();
            placeHalf(canvas, PLUS_PART);
            begin(canvas, 15, 8, 75, 68, corner);
            Icons.draw(canvas, "plus", 45, 38, 22, WHITE);
            canvas.restore();
            canvas.restore();

            canvas.save();
            placeHalf(canvas, POWER_PART);
            begin(canvas, POWER.left, POWER.top, POWER.right, POWER.bottom, corner);
            if (powerAlpha > 0) {
                circle(canvas, 348, 38, 14 + 10 * powerSize, fade(0xB0000000, powerAlpha));
            }
            Icons.draw(canvas, "power", 348, 38, 20 + 8 * powerSize, WHITE);
            canvas.restore();
            canvas.restore();
        }

        // плеер
        if (tile(canvas, 2, 0, 2, 2, 32, TILE)) {
            drawPlayers(canvas, x(2), TOP);
            end(canvas);
        }

        // под подключениями
        button(canvas, 0, 2, "key", vpn ? LIGHT : TILE, vpn ? BLUE : WHITE);
        button(canvas, 1, 2, "moon", dnd ? LIGHT : TILE, dnd ? BLUE : WHITE);
        capsule(canvas, 0, 3, "qr", "QR-сканер", null);
        capsule(canvas, 0, 4, "eq", "Shazam", null);

        // под плеером
        slider(canvas, BRIGHTNESS);
        slider(canvas, VOLUME);
        button(canvas, 2, 4, "torch", torch ? LIGHT : TILE, torch ? BLUE : WHITE);
        button(canvas, 3, 4, ringer == 0 ? "silent" : ringer == 1 ? "vibration" : "bell",
                ringer == 2 ? TILE : LIGHT, ringer == 2 ? WHITE : RED);

        // нижний ряд
        button(canvas, 0, 5, "calc", TILE, WHITE);
        button(canvas, 1, 5, "saver", saver ? LIGHT : TILE, saver ? 0xFFFFA000 : WHITE);
        button(canvas, 2, 5, "screenshot", TILE, WHITE);
        button(canvas, 3, 5, "record", recording ? LIGHT : TILE, recording ? RED : WHITE);
    }

    // ---- плитка подключений ----

    private static final String[] NAMES = {"Wi-Fi", "Мобильный интернет", "Bluetooth",
            "GPS", "Точка доступа", "Режим «В самолёте»"};
    private static final String[] ICONS = {"wifi", "cell", "bt", "location", "link", "plane"};
    private static final int[] COLORS = {BLUE, GREEN, BLUE, BLUE, GREEN, ORANGE};
    // где значок стоит в свёрнутой плитке: x, y, радиус круга, размер значка
    private static final float[][] SMALL = {
            {40, 40, 28, 28},
            {111, 40, 28, 28},
            {40, 111, 28, 28},
            {95, 95, 12.5f, 15},
            {127, 95, 12.5f, 15},
            {95, 127, 12.5f, 15},
    };

    boolean isOn(int item) {
        switch (item) {
            case WIFI: return wifiOn;
            case DATA: return dataOn;
            case BLUETOOTH: return bluetooth;
            case GPS: return location;
            case HOTSPOT: return hotspot;
            case AIRPLANE: return airplane;
            case VPN: return vpn;
            case DND: return dnd;
            case TORCH: return torch;
            default: return saver;
        }
    }

    void setOn(int item, boolean on) {
        switch (item) {
            case WIFI: wifiOn = on; break;
            case DATA: dataOn = on; break;
            case BLUETOOTH: bluetooth = on; break;
            case GPS: location = on; break;
            case HOTSPOT: hotspot = on; break;
            case AIRPLANE: airplane = on; break;
            case VPN: vpn = on; break;
            case DND: dnd = on; break;
            case TORCH: torch = on; break;
            default: saver = on; break;
        }
    }

    /** Большой значок свёрнутой плитки под пальцем или -1. */
    static int iconAt(float x, float y) {
        for (int i = 0; i < 3; i++) {
            if (Math.hypot(x - LEFT - SMALL[i][0], y - TOP - SMALL[i][1]) <= 32) return i;
        }
        return -1;
    }

    /** Маленькая кнопка в этой клетке сетки под пальцем? */
    /** Вся плитка подключений, включая её кнопки. */
    static boolean onPlate(float x, float y) {
        return x >= LEFT && x <= LEFT + PLAYER && y >= TOP && y <= TOP + PLAYER;
    }

    static boolean onButton(float x, float y, int column, int row) {
        return Math.hypot(x - x(column) - CELL / 2, y - TOP - row * STEP - CELL / 2)
                <= CELL / 2;
    }

    /** Широкая плитка на две колонки. */
    static boolean onCapsule(float x, float y, int column, int row) {
        float inX = x - x(column), inY = y - TOP - row * STEP;
        return inX >= 0 && inX <= STEP + CELL && inY >= 0 && inY <= CELL;
    }

    /** Строка развёрнутой плитки под пальцем или -1. */
    static int rowAt(float x, float y, int rows) {
        float inside = y - ROW_TOP;
        if (x < LEFT || x > LEFT + 317 || inside < 0 || inside % ROW_STEP > CELL) return -1;
        int row = (int) (inside / ROW_STEP);
        return row < rows ? row : -1;
    }

    private String subtitle(int item) {
        if (!isOn(item)) return "Выкл.";
        if (item == WIFI && !wifiName.isEmpty()) return wifiName;
        return "Вкл.";
    }

    /**
     * Одни и те же элементы в обоих состояниях: при развороте фон плитки растекается
     * в строки, а значки летят на свои места.
     */
    private void drawConnectivity(Canvas canvas) {
        float e = expand;
        float shown = rowAlpha(0);
        float other = Math.max(Math.max(vpnExpand, recExpand),
                Math.max(mixExpand, torchExpand)); // открыта другая
        float alpha = shown * (1 - clamp(other * 1.6f));
        if (alpha <= 0) return;

        canvas.save();
        // при развороте VPN отступает к центру вместе с остальными плитками
        stepBack(canvas, other);
        placePanel(canvas, 0, e, 132, ROW_TOP + NAMES.length * ROW_STEP - 12);
        // гаснет отдельно от движения: иначе прозрачность сдвигала бы плитку вверх
        appear(canvas, shown * (1 - clamp(e)) + clamp(e), 0);
        begin(canvas, 0, 0, WIDTH, HEIGHT, alpha);

        for (int i = 0; i < NAMES.length; i++) {
            float rowTop = ROW_TOP + i * ROW_STEP;
            // общий фон свёрнутой плитки гаснет, фоны строк проявляются
            rect.set(LEFT, lerp(TOP, rowTop, e),
                    lerp(LEFT + 151, LEFT + 317, e), lerp(TOP + 151, rowTop + 68, e));
            float radius = lerp(32, 30, e);
            paint.setColor(fade(TILE, clamp(e * 1.6f - 0.6f)));
            if (e > 0) canvas.drawRoundRect(rect, radius, radius, paint);
        }
        if (e < 1) {
            rect.set(LEFT, TOP, lerp(LEFT + 151, LEFT + 317, e), lerp(TOP + 151, ROW_TOP + NAMES.length * ROW_STEP - 12, e));
            paint.setColor(fade(TILE, 1 - clamp(e * 1.6f - 0.6f)));
            canvas.drawRoundRect(rect, 32, 32, paint);
        }

        for (int i = 0; i < NAMES.length; i++) {
            float rowTop = ROW_TOP + i * ROW_STEP;
            float[] small = SMALL[i];
            float cx = lerp(LEFT + small[0], LEFT + 36, e);
            float cy = lerp(TOP + small[1], rowTop + 34, e);
            circle(canvas, cx, cy, lerp(small[2], 22, e),
                    color("c" + i, isOn(i) ? COLORS[i] : OFF));
            Icons.draw(canvas, ICONS[i], cx, cy, lerp(small[3], 24, e), WHITE);

            float label = clamp(e * 2.5f - 1.3f);
            if (label > 0) {
                text(canvas, NAMES[i], cx + 34, cy - 3, 15, fade(WHITE, label),
                        Paint.Align.LEFT, true);
                text(canvas, subtitle(i), cx + 34, cy + 16, 13, fade(GREY, label),
                        Paint.Align.LEFT, false);
            }
        }
        canvas.restore();
        canvas.restore();
    }

    // ---- список VPN ----

    // ---- плеер ----

    static final class Track {
        String title, artist;
        Bitmap art;
        boolean playing;
    }

    static final float PLAYER = STEP + CELL; // сторона плитки плеера
    private static final float SHRINK = 0.17f, PAGE_GAP = 10;

    Track[] tracks = new Track[0]; // пусто: ничего не воспроизводится
    float page;     // 0 — первый плеер, дробное значение между соседними
    float lift;     // 0..1: пока листают, карточки уменьшены и видна подложка
    boolean paging; // палец на плитке

    /** Расстояние между соседними карточками при пролистывании. */
    static float pagePitch() {
        return PLAYER * (1 - SHRINK) + PAGE_GAP;
    }

    static boolean onPlayer(float x, float y) {
        float inX = x - x(2), inY = y - TOP;
        return inX >= 0 && inX <= PLAYER && inY >= 0 && inY <= PLAYER;
    }

    private final Path pageClip = new Path();

    /** Стопка карточек: по одной на плеер, листается по вертикали. */
    private void drawPlayers(Canvas canvas, float x, float y) {
        if (lift > 0) {
            round(canvas, x, y, x + PLAYER, y + PLAYER, 32, fade(0x30FFFFFF, lift));
        }
        canvas.save();
        rect.set(x, y, x + PLAYER, y + PLAYER);
        pageClip.reset();
        pageClip.addRoundRect(rect, 32, 32, Path.Direction.CW);
        canvas.clipPath(pageClip);
        float scale = 1 - SHRINK * lift;
        for (int i = 0; i < Math.max(1, tracks.length); i++) {
            float offset = i - page;
            if (Math.abs(offset) >= 1.5f) continue;
            canvas.save();
            canvas.translate(0, offset * (PLAYER * scale + PAGE_GAP));
            canvas.scale(scale, scale, x + PLAYER / 2, y + PLAYER / 2);
            if (lift > 0) {
                round(canvas, x, y, x + PLAYER, y + PLAYER, 32, fade(TILE, lift));
            }
            drawPlayer(canvas, x, y, i < tracks.length ? tracks[i] : null);
            canvas.restore();
        }
        canvas.restore();

        // точки справа: которая карточка из скольких
        if (lift > 0 && tracks.length > 1) {
            float dot = y + PLAYER / 2 - (tracks.length - 1) * 4.5f;
            for (int i = 0; i < tracks.length; i++) {
                float near = clamp(1 - Math.abs(i - page));
                circle(canvas, x + PLAYER + 7, dot + i * 9, 2.5f,
                        fade(WHITE, lift * (0.35f + 0.65f * near)));
            }
        }
    }
    static final int PLAYER_OUTPUT = 0, PLAYER_PREV = 1, PLAYER_PLAY = 2, PLAYER_NEXT = 3;

    /** Кнопка плеера под пальцем или -1. */
    static int playerAt(float x, float y) {
        float inX = x - x(2), inY = y - TOP;
        if (Math.hypot(inX - 124, inY - 30) <= 24) return PLAYER_OUTPUT;
        if (inY < 104 || inY > STEP + CELL || inX < 10 || inX > STEP + CELL - 10) return -1;
        return inX < 55 ? PLAYER_PREV : inX < 97 ? PLAYER_PLAY : PLAYER_NEXT;
    }

    private final Path artShape = new Path();
    private final android.graphics.Rect artPart = new android.graphics.Rect();

    private void drawPlayer(Canvas canvas, float x, float y, Track track) {
        boolean has = track != null;
        Bitmap art = has ? track.art : null;
        rect.set(x + 14, y + 12, x + 66, y + 64);
        if (art != null) {
            canvas.save();
            artShape.reset();
            artShape.addRoundRect(rect, 10, 10, Path.Direction.CW);
            canvas.clipPath(artShape);
            // обрезаем до квадрата по центру
            int side = Math.min(art.getWidth(), art.getHeight());
            int left = (art.getWidth() - side) / 2, top = (art.getHeight() - side) / 2;
            artPart.set(left, top, left + side, top + side);
            paint.setColor(WHITE);
            canvas.drawBitmap(art, artPart, rect, paint);
            canvas.restore();
        } else {
            round(canvas, x + 14, y + 12, x + 66, y + 64, 10, 0x33FFFFFF);
            Icons.draw(canvas, "music", x + 40, y + 38, 24, GREY);
        }
        circle(canvas, x + 124, y + 30, 16, OFF);
        Icons.draw(canvas, "cast", x + 124, y + 30, 17, WHITE);
        if (has) {
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            text(canvas, fit(track.title, 123, 13), x + 14, y + 84, 13, WHITE,
                    Paint.Align.LEFT, true);
            if (track.artist != null) {
                paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
                text(canvas, fit(track.artist, 123, 12), x + 14, y + 100, 12, GREY,
                        Paint.Align.LEFT, false);
            }
        } else {
            text(canvas, "Не воспроизводится", x + 75.5f, y + 94, 12.5f, GREY,
                    Paint.Align.CENTER, false);
        }
        int color = has ? WHITE : GREY;
        Icons.draw(canvas, "prev", x + 34, y + 124, 30, color);
        Icons.draw(canvas, has && track.playing ? "pause" : "play", x + 76, y + 124, 40, color);
        Icons.draw(canvas, "next", x + 118, y + 124, 30, color);
    }

    int vpnRows() {
        return Math.max(listNames.length, 1); // без приложений одна строка-подсказка
    }

    /** Плитка VPN или плеер разворачивается в список, как подключения. */
    private void drawVpnPanel(Canvas canvas) {
        float e = vpnExpand;
        if (e <= 0) return;
        int count = vpnRows();
        // откуда вырастает список: плитка VPN или плеер
        float from = listIsOutputs ? x(2) : LEFT;
        float size = listIsOutputs ? STEP + CELL : CELL;
        float top = listIsOutputs ? TOP : TOP + 2 * STEP;
        float split = clamp(e * 1.6f - 0.6f); // общий фон распадается на строки

        canvas.save();
        placePanel(canvas, 0, e, ROW_TOP - 46, ROW_TOP + count * ROW_STEP - 12);
        begin(canvas, 0, 0, WIDTH, HEIGHT, clamp(e * 4));
        rect.set(lerp(from, LEFT, e), lerp(top, ROW_TOP, e), lerp(from + size, LEFT + 317, e),
                lerp(top + size, ROW_TOP + count * ROW_STEP - 12, e));
        paint.setColor(fade(TILE, 1 - split));
        canvas.drawRoundRect(rect, lerp(34, 32, e), lerp(34, 32, e), paint);

        float label = clamp(e * 2.5f - 1.3f);
        if (label > 0) {
            text(canvas, listIsOutputs ? "Вывод звука" : "Подключиться к…", WIDTH / 2, ROW_TOP - 22, 17, fade(WHITE, label),
                    Paint.Align.CENTER, true);
        }
        for (int i = 0; i < count; i++) {
            float rowTop = ROW_TOP + i * ROW_STEP;
            rect.set(lerp(from, LEFT, e), lerp(top, rowTop, e),
                    lerp(from + size, LEFT + 317, e), lerp(top + size, rowTop + CELL, e));
            paint.setColor(fade(TILE, split));
            canvas.drawRoundRect(rect, lerp(34, 30, e), lerp(34, 30, e), paint);

            float cx = lerp(from + size / 2, LEFT + 36, e);
            float cy = lerp(top + size / 2, rowTop + 34, e);
            if (listImages != null && i < listImages.length) {
                canvas.save();
                canvas.translate(cx - 22, cy - 22);
                canvas.scale(44 / 144f, 44 / 144f);
                listImages[i].setBounds(0, 0, 144, 144);
                listImages[i].draw(canvas);
                canvas.restore();
            } else {
                circle(canvas, cx, cy, 22, i == listSelected ? BLUE : OFF);
                Icons.draw(canvas, listIcons != null && i < listIcons.length ? listIcons[i] : "key",
                        cx, cy, 24, WHITE);
            }
            if (label > 0) {
                String name = i < listNames.length ? listNames[i] : "Настройки VPN";
                paint.setTextSize(15);
                text(canvas, fit(name, 240, 15), cx + 34, cy + 5, 15, fade(WHITE, label),
                        Paint.Align.LEFT, true);
            }
        }
        canvas.restore();
        canvas.restore();
    }

    // ---- окно записи экрана ----

    private static final String[] REC_NAMES = {"Звук", "Показывать касания",
            "Кнопка остановки", "Низкое качество", "Увеличенный лимит", "Без отсчёта",
            "Кодек HEVC"};
    private static final String[] REC_HINTS = {null, null, "Можно передвинуть",
            "Файл меньше", "Запись до 15 ГБ", "Не ждать 3 секунды", "Сжимает эффективнее"};
    private static final String[] REC_ICONS = {"mic", "touch", "dot", "sd", "storage",
            "timer", "hevc"};
    private static final String[] SOURCES = {"Звук устройства", "Микрофон",
            "Устройство и микрофон"};

    /** Строка окна записи, REC_START, REC_CANCEL или -1. */
    static int recAt(float x, float y) {
        if (REC_START_AT.contains(x, y)) return REC_START;
        if (REC_CANCEL_AT.contains(x, y)) return REC_CANCEL;
        if (x < LEFT || x > LEFT + 317 || y < REC_TOP || y >= REC_TOP + 7 * REC_ROW) return -1;
        return (int) ((y - REC_TOP) / REC_ROW);
    }

    /** Переключатель справа в строке; левее него строка звука меняет источник. */
    static boolean onRecSwitch(float x) {
        return x > LEFT + 317 - 80;
    }

    /** Окно вырастает из кнопки записи. */
    private void drawRecordPanel(Canvas canvas) {
        float e = recExpand;
        if (e <= 0) return;
        float fromX = x(3), fromY = TOP + 5 * STEP;
        canvas.save();
        placePanel(canvas, 1, e, REC_TOP - 48, REC_CANCEL_AT.bottom);
        begin(canvas, 0, 0, WIDTH, HEIGHT, clamp(e * 4));
        rect.set(lerp(fromX, LEFT, e), lerp(fromY, REC_TOP, e),
                lerp(fromX + CELL, LEFT + 317, e), lerp(fromY + CELL, REC_TOP + 7 * REC_ROW, e));
        paint.setColor(TILE);
        canvas.drawRoundRect(rect, lerp(34, 30, e), lerp(34, 30, e), paint);

        float shown = clamp(e * 1.8f - 0.2f);
        if (shown > 0) {
            // всё содержимое, включая заголовок и кнопки, растёт из плитки вместе с фоном
            float grow = rect.width() / 317;
            canvas.save();
            canvas.translate(rect.centerX(), rect.centerY());
            canvas.scale(grow, grow);
            canvas.translate(-(LEFT + 317 / 2f), -(REC_TOP + 7 * REC_ROW / 2));
            text(canvas, "Запись экрана", WIDTH / 2, REC_TOP - 26, 20, fade(WHITE, shown),
                    Paint.Align.CENTER, true);
            for (int i = 0; i < 7; i++) {
                float y = REC_TOP + i * REC_ROW + REC_ROW / 2;
                boolean on = recOptions[i];
                circle(canvas, LEFT + 32, y, 18,
                        fade(color("ro" + i, on ? BLUE : OFF), shown));
                Icons.draw(canvas, REC_ICONS[i], LEFT + 32, y, 21, fade(WHITE, shown));
                String hint = i == REC_AUDIO ? SOURCES[recSource] + "  ›" : REC_HINTS[i];
                text(canvas, REC_NAMES[i], LEFT + 60, y + (hint == null ? 5 : -2), 15,
                        fade(WHITE, shown), Paint.Align.LEFT, true);
                if (hint != null) {
                    text(canvas, hint, LEFT + 60, y + 15, 12, fade(GREY, shown),
                            Paint.Align.LEFT, false);
                }
                // переключатель
                float left = LEFT + 317 - 65;
                round(canvas, left, y - 15, left + 51, y + 16, 15.5f,
                        fade(color("rs" + i, on ? GREEN : OFF), shown));
                float knob = fade("rk" + i, on ? 1 : 0, 200);
                circle(canvas, left + 15.5f + 20 * knob, y + 0.5f, 13.5f, fade(WHITE, shown));
            }
            round(canvas, REC_START_AT.left, REC_START_AT.top, REC_START_AT.right,
                    REC_START_AT.bottom, 28, fade(RED, shown));
            text(canvas, "Начать запись", WIDTH / 2, REC_START_AT.top + 34, 17,
                    fade(WHITE, shown), Paint.Align.CENTER, true);
            round(canvas, REC_CANCEL_AT.left, REC_CANCEL_AT.top, REC_CANCEL_AT.right,
                    REC_CANCEL_AT.bottom, 28, fade(TILE, shown));
            text(canvas, "Отмена", WIDTH / 2, REC_CANCEL_AT.top + 34, 17, fade(WHITE, shown),
                    Paint.Align.CENTER, false);
            canvas.restore();
        }
        canvas.restore();
        canvas.restore();
    }

    // ---- общие элементы ----

    private static float x(int column) {
        return LEFT + column * STEP;
    }

    /** Плитки появляются по очереди сверху вниз. */
    private float rowAlpha(int row) {
        return clamp(content * 1.35f - row * 0.05f);
    }

    private void stepBack(Canvas canvas, float amount) {
        float back = 1 - 0.08f * clamp(amount);
        canvas.scale(back, back, viewW / 2, viewH / 2);
    }

    /** Подрастание и спуск при появлении, расхождение рядов при дотягивании. */
    private void appear(Canvas canvas, float alpha, int row) {
        float scale = 0.84f + 0.16f * alpha;
        canvas.translate(0, -24 * (1 - alpha) + stretch * (row + 2) / 6f);
        canvas.scale(scale, scale, WIDTH / 2, TOP);
    }

    /** Фон плитки. Если вернулось true, после содержимого нужно вызвать end(). */
    private boolean tile(Canvas canvas, int column, int row, int width, int height,
            float radius, int color) {
        float alpha = rowAlpha(row) * (1 - clamp(unfolded() * 1.6f));
        if (alpha <= 0) return false;
        float left = x(column), top = TOP + row * STEP;
        float right = left + width * STEP - 15, bottom = top + height * STEP - 15;
        canvas.save();
        // при развороте подключений остальное отступает назад
        stepBack(canvas, unfolded());
        placeHalf(canvas, row < 4 ? 0 : 1);
        appear(canvas, rowAlpha(row), row);
        begin(canvas, left, top, right, bottom, alpha);
        round(canvas, left, top, right, bottom, radius, color);
        return true;
    }

    private void end(Canvas canvas) {
        canvas.restore();
        canvas.restore();
    }

    private void button(Canvas canvas, int column, int row, String icon, int back, int front) {
        String key = column + ":" + row;
        back = color("back" + key, back);
        front = color("front" + key, front);
        boolean flashlight = column == 2 && row == 4;
        if (flashlight && torchExpand > 0) return; // развёрнутая панель рисует её сама
        canvas.save();
        if (flashlight && torchPress > 0) {
            float grow = 1 + 0.12f * torchPress;
            canvas.scale(grow, grow, x(column) + CELL / 2, TOP + row * STEP + CELL / 2);
        }
        if (!tile(canvas, column, row, 1, 1, CELL / 2, back)) {
            canvas.restore();
            return;
        }
        Icons.draw(canvas, icon, x(column) + CELL / 2, TOP + row * STEP + CELL / 2, 30, front);
        end(canvas);
        canvas.restore();
    }

    private void capsule(Canvas canvas, int column, int row, String icon, String title,
            String subtitle) {
        if (!tile(canvas, column, row, 2, 1, 30, TILE)) return;
        float x = x(column), y = TOP + row * STEP;
        circle(canvas, x + 33, y + 34, 21, OFF);
        Icons.draw(canvas, icon, x + 33, y + 34, 24, WHITE);
        if (subtitle == null) {
            text(canvas, title, x + 60, y + 39, 11.5f, WHITE, Paint.Align.LEFT, true);
        } else {
            text(canvas, title, x + 60, y + 31, 11.5f, WHITE, Paint.Align.LEFT, true);
            text(canvas, subtitle, x + 60, y + 47, 11.5f, GREY, Paint.Align.LEFT, false);
        }
        end(canvas);
    }

    /** Ползунок под пальцем или -1. */
    static int sliderAt(float x, float y) {
        float top = TOP + 2 * STEP;
        if (y < top || y > top + SLIDER_HEIGHT) return -1;
        for (int i = 0; i < 2; i++) {
            float left = x(2 + i);
            if (x >= left && x <= left + CELL) return i;
        }
        return -1;
    }

    private void slider(Canvas canvas, int which) {
        // под пальцем значение идёт сразу, изменения извне (кнопки, автояркость) плавно
        float value = fade("slider" + which, sliders[which], dragged == which ? 0 : 200);
        // развёрнутый микшер рисует этот ползунок сам
        if (which == VOLUME && mixExpand > 0) return;
        canvas.save();
        if (which == VOLUME && volumePress > 0) {
            float grow = 1 + 0.07f * volumePress;
            canvas.scale(grow, grow, x(3) + CELL / 2, TOP + 2 * STEP + SLIDER_HEIGHT / 2);
        }
        if (!tile(canvas, 2 + which, 2, 1, 2, 24, TILE)) {
            canvas.restore();
            return;
        }
        float left = x(2 + which), top = TOP + 2 * STEP, height = SLIDER_HEIGHT;
        // заливка обрезана по скруглению самого ползунка
        canvas.save();
        canvas.clipRect(left, top + height * (1 - value), left + CELL, top + height);
        round(canvas, left, top, left + CELL, top + height, 24, LIGHT);
        canvas.restore();
        float cx = left + CELL / 2, cy = top + height - 34;
        if (which == BRIGHTNESS) drawSun(canvas, cx, cy, value, 0xFFFFC400, 1);
        else drawSpeaker(canvas, cx, cy, value);
        end(canvas);
        canvas.restore();
    }

    /** Солнце растёт вместе с яркостью: и диск, и лучи. */
    private void drawSun(Canvas canvas, float cx, float cy, float value, int color, float rays) {
        paint.setColor(color);
        canvas.drawCircle(cx, cy, 4 + 2.5f * value, paint);
        if (rays <= 0) return;
        paint.setColor(fade(color, rays));
        float from = 8 + 2 * value;
        float to = from + 0.5f + 3.5f * value;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.4f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 8; i++) {
            float cos = (float) Math.cos(Math.PI / 4 * i);
            float sin = (float) Math.sin(Math.PI / 4 * i);
            canvas.drawLine(cx + from * cos, cy + from * sin, cx + to * cos, cy + to * sin,
                    paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }

    // значения громкости, с которых появляется первая, вторая и третья волна
    private static final float[] WAVE_FROM = {0.10f, 0.50f, 0.90f};
    private static final float[] WAVE_RADIUS = {5.6f, 9.6f, 13.6f};
    private static final float[] WAVE_WIDTH = {5.75f, 4f, 4f}; // насколько расширяет значок
    private static final float SPEAKER_WIDTH = 10.5f;
    private static final PorterDuffXfermode CLEAR = new PorterDuffXfermode(PorterDuff.Mode.CLEAR);

    /**
     * Значок меняется не вслед за пальцем, а на порогах: каждое изменение идёт
     * своей анимацией, и вся композиция остаётся по центру.
     */
    private void drawSpeaker(Canvas canvas, float cx, float cy, float value) {
        float[] waves = new float[3];
        float width = SPEAKER_WIDTH;
        for (int i = 0; i < 3; i++) {
            waves[i] = fade("wave" + i, value >= WAVE_FROM[i] ? 1 : 0, 250);
            width += WAVE_WIDTH[i] * waves[i];
        }
        float left = cx - width / 2;
        float slash = fade("slash", value < 0.02f ? 1 : 0, 250);

        // слой нужен, чтобы вокруг черты был просвет в самом динамике
        if (slash > 0) begin(canvas, cx - 18, cy - 16, cx + 18, cy + 16, 1);
        Icons.draw(canvas, "speaker", left + 5.83f, cy, 28, BLUE);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(2.3f);
        float origin = left + SPEAKER_WIDTH - 1;
        for (int i = 0; i < 3; i++) {
            if (waves[i] <= 0) continue;
            float r = WAVE_RADIUS[i];
            rect.set(origin - r, cy - r, origin + r, cy + r);
            paint.setColor(fade(BLUE, waves[i]));
            canvas.drawArc(rect, -42, 84, false, paint);
        }

        if (slash > 0) {
            // верхний конец закреплён, нижний подтягивается к нему
            float x = cx - 9, y = cy - 10;
            float toX = x + 18 * slash, toY = y + 20 * slash;
            paint.setXfermode(CLEAR);
            paint.setStrokeWidth(6);
            canvas.drawLine(x, y, toX, toY, paint);
            paint.setXfermode(null);
            paint.setStrokeWidth(2.5f);
            paint.setColor(BLUE);
            canvas.drawLine(x, y, toX, toY, paint);
            canvas.restore();
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }

    // ---- плавные переходы ----

    private static final class Fade {
        float from;
        float to;
        int fromColor;
        int toColor;
        long start;
    }

    /** Цвет плавно перетекает к новому за FADE_MS. */
    private int color(String key, int target) {
        Fade f = fades.get(key);
        if (f == null) {
            f = new Fade();
            f.fromColor = f.toColor = target;
            fades.put(key, f);
        }
        float t = progress(f.start, FADE_MS);
        if (target != f.toColor) {
            f.fromColor = mix(f.fromColor, f.toColor, t);
            f.toColor = target;
            f.start = now;
            t = 0;
        }
        if (t < 1) animating = animating || f.fromColor != f.toColor;
        return mix(f.fromColor, f.toColor, t);
    }

    /** То же для числа; при duration = 0 значение берётся сразу. */
    private float fade(String key, float target, int duration) {
        Fade f = fades.get(key);
        if (f == null || duration == 0) {
            if (f == null) fades.put(key, f = new Fade());
            f.from = f.to = target;
            return target;
        }
        float t = progress(f.start, duration);
        if (target != f.to) {
            f.from = lerp(f.from, f.to, t);
            f.to = target;
            f.start = now;
            t = 0;
        }
        if (t < 1 && f.from != f.to) animating = true;
        return lerp(f.from, f.to, t);
    }

    private float progress(long start, int duration) {
        float t = clamp((now - start) / (float) duration);
        return t * t * (3 - 2 * t);
    }

    private static int mix(int from, int to, float t) {
        int result = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int a = (from >>> shift) & 0xFF;
            int b = (to >>> shift) & 0xFF;
            result |= Math.round(a + (b - a) * t) << shift;
        }
        return result;
    }

    // ---- примитивы ----

    private void begin(Canvas canvas, float l, float t, float r, float b, float alpha) {
        layer.set(l - 12, t - 12, r + 12, b + 12);
        canvas.saveLayerAlpha(layer, Math.round(255 * clamp(alpha)));
    }

    private void round(Canvas canvas, float l, float t, float r, float b, float radius,
            int color) {
        rect.set(l, t, r, b);
        paint.setColor(color);
        canvas.drawRoundRect(rect, radius, radius, paint);
    }

    private void circle(Canvas canvas, float cx, float cy, float radius, int color) {
        paint.setColor(color);
        canvas.drawCircle(cx, cy, radius, paint);
    }

    private void text(Canvas canvas, String value, float x, float y, float size, int color,
            Paint.Align align, boolean medium) {
        paint.setColor(color);
        paint.setTextSize(size);
        paint.setTextAlign(align);
        paint.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif",
                Typeface.NORMAL));
        canvas.drawText(value, x, y, paint);
    }

    private static int fade(int color, float amount) {
        return (Math.round((color >>> 24) * clamp(amount)) << 24) | (color & 0xFFFFFF);
    }

    private static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }

    static float clamp(float value) {
        return value < 0 ? 0 : value > 1 ? 1 : value;
    }
}
