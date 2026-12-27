package my.control.center;

import android.graphics.Canvas;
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

    String[] vpnNames = {};
    Drawable[] vpnIcons = {};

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
        drawStatus(canvas);
        if (content > 0) drawTiles(canvas);
        drawConnectivity(canvas);
        drawVpnPanel(canvas);
    }

    /** Насколько развёрнута любая из плиток: остальное в это время прячется. */
    float unfolded() {
        return Math.max(expand, vpnExpand);
    }

    /** Строка оператора и батареи выезжает с места статус-бара. */
    private void drawStatus(Canvas canvas) {
        float alpha = clamp(open * 2 - 0.6f) * (1 - clamp(unfolded() * 2));
        if (alpha <= 0) return;
        float y = 38 + 63 * Math.min(open, 1) + stretch * 0.15f;
        begin(canvas, 0, y - 20, WIDTH, y + 20, alpha);
        // справа только батарея с процентами
        drawBattery(canvas, y);
        text(canvas, battery + "%", 322, y + 5, 14, WHITE, Paint.Align.RIGHT, true);
        float end = 322 - paint.measureText(battery + "%") - 8;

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
        float corner = content * (1 - clamp(unfolded() * 2));
        if (corner > 0) {
            begin(canvas, 0, 0, WIDTH, 70, corner);
            Icons.draw(canvas, "plus", 45, 38, 22, WHITE);
            if (powerAlpha > 0) {
                circle(canvas, 348, 38, 14 + 10 * powerSize, fade(0xB0000000, powerAlpha));
            }
            Icons.draw(canvas, "power", 348, 38, 20 + 8 * powerSize, WHITE);
            canvas.restore();
        }

        // плеер
        if (tile(canvas, 2, 0, 2, 2, 32, TILE)) {
            float x = x(2), y = TOP;
            round(canvas, x + 14, y + 14, x + 64, y + 64, 12, 0x33FFFFFF);
            Icons.draw(canvas, "music", x + 39, y + 39, 24, GREY);
            circle(canvas, x + 124, y + 30, 16, OFF);
            Icons.draw(canvas, "cast", x + 124, y + 30, 17, WHITE);
            text(canvas, "Не воспроизводится", x + 75.5f, y + 98, 12.5f, GREY,
                    Paint.Align.CENTER, false);
            Icons.draw(canvas, "prev", x + 34, y + 124, 30, WHITE);
            Icons.draw(canvas, "play", x + 76, y + 124, 40, WHITE);
            Icons.draw(canvas, "next", x + 118, y + 124, 30, WHITE);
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
        float alpha = shown * (1 - clamp(vpnExpand * 1.6f));
        if (alpha <= 0) return;

        canvas.save();
        // при развороте VPN отступает к центру вместе с остальными плитками
        stepBack(canvas, vpnExpand);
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

    int vpnRows() {
        return Math.max(vpnNames.length, 1); // без приложений одна строка-подсказка
    }

    /** Плитка VPN разворачивается в список приложений, как подключения. */
    private void drawVpnPanel(Canvas canvas) {
        float e = vpnExpand;
        if (e <= 0) return;
        int count = vpnRows();
        float top = TOP + 2 * STEP;
        float split = clamp(e * 1.6f - 0.6f); // общий фон распадается на строки

        begin(canvas, 0, 0, WIDTH, HEIGHT, clamp(e * 4));
        rect.set(LEFT, lerp(top, ROW_TOP, e), lerp(LEFT + CELL, LEFT + 317, e),
                lerp(top + CELL, ROW_TOP + count * ROW_STEP - 12, e));
        paint.setColor(fade(TILE, 1 - split));
        canvas.drawRoundRect(rect, lerp(34, 32, e), lerp(34, 32, e), paint);

        float label = clamp(e * 2.5f - 1.3f);
        if (label > 0) {
            text(canvas, "Подключиться к…", WIDTH / 2, ROW_TOP - 22, 17, fade(WHITE, label),
                    Paint.Align.CENTER, true);
        }
        for (int i = 0; i < count; i++) {
            float rowTop = ROW_TOP + i * ROW_STEP;
            rect.set(LEFT, lerp(top, rowTop, e), lerp(LEFT + CELL, LEFT + 317, e),
                    lerp(top + CELL, rowTop + CELL, e));
            paint.setColor(fade(TILE, split));
            canvas.drawRoundRect(rect, lerp(34, 30, e), lerp(34, 30, e), paint);

            float cx = lerp(LEFT + CELL / 2, LEFT + 36, e);
            float cy = lerp(top + CELL / 2, rowTop + 34, e);
            if (i < vpnIcons.length) {
                canvas.save();
                canvas.translate(cx - 22, cy - 22);
                canvas.scale(44 / 144f, 44 / 144f);
                vpnIcons[i].setBounds(0, 0, 144, 144);
                vpnIcons[i].draw(canvas);
                canvas.restore();
            } else {
                circle(canvas, cx, cy, 22, OFF);
                Icons.draw(canvas, "key", cx, cy, 24, WHITE);
            }
            if (label > 0) {
                String name = i < vpnNames.length ? vpnNames[i] : "Настройки VPN";
                paint.setTextSize(15);
                text(canvas, fit(name, 240, 15), cx + 34, cy + 5, 15, fade(WHITE, label),
                        Paint.Align.LEFT, true);
            }
        }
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
        canvas.scale(back, back, WIDTH / 2, HEIGHT / 2);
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
        if (!tile(canvas, column, row, 1, 1, CELL / 2, back)) return;
        Icons.draw(canvas, icon, x(column) + CELL / 2, TOP + row * STEP + CELL / 2, 30, front);
        end(canvas);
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
        if (!tile(canvas, 2 + which, 2, 1, 2, 24, TILE)) return;
        float left = x(2 + which), top = TOP + 2 * STEP, height = SLIDER_HEIGHT;
        // заливка обрезана по скруглению самого ползунка
        canvas.save();
        canvas.clipRect(left, top + height * (1 - value), left + CELL, top + height);
        round(canvas, left, top, left + CELL, top + height, 24, LIGHT);
        canvas.restore();
        float cx = left + CELL / 2, cy = top + height - 34;
        if (which == BRIGHTNESS) drawSun(canvas, cx, cy, value);
        else drawSpeaker(canvas, cx, cy, value);
        end(canvas);
    }

    /** Солнце растёт вместе с яркостью: и диск, и лучи. */
    private void drawSun(Canvas canvas, float cx, float cy, float value) {
        paint.setColor(0xFFFFC400);
        canvas.drawCircle(cx, cy, 4 + 2.5f * value, paint);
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
        layer.set(l - 4, t - 4, r + 4, b + 4);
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
