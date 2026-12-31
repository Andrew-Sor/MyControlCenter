package my.control.center;

import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;

import de.robv.android.xposed.XposedBridge;

/** Анимации и жесты. Само рисование в Painter. */
final class ControlCenterView extends View {

    interface Host {
        void onOpenChanged(float open);
        void onClosed();
        void onPowerMenu();
        void onResized();
    }

    private static final float SCRIM = 0.14f;          // затемнение фона
    private static final float EXPANDED_SCRIM = 0.22f; // добавка при развороте плитки
    private static final float CONTENT_AT = 0.45f;     // с какого места появляются плитки
    private static final int OPEN_MS = 300;
    private static final int CONTENT_MS = 320;
    private static final int EXPAND_MS = 450;
    private static final int POWER_HOLD_MS = 500; // сколько держать, чтобы сработало
    private static final int STATUS_MS = 1000; // как часто обновлять строку статуса
    private static final String CALCULATOR = "com.sadellie.unitto";
    private static final String SHAZAM = "com.shazam.android";
    private static final int SCREENSHOT_DELAY_MS = 200; // чтобы окно и размытие успели уйти
    private static final int ROTATE_MS = 450;
    private static final int ROTATE_DELAY_MS = 40; // пока система покажет первый кадр

    private static final float BLUR_CONTENT_DP = 18;
    private static final float CONTENT_DIM = 0.3f;

    private final RenderNode blurred = new RenderNode("privacy");
    private final Painter painter = new Painter();
    private int rotation = -1; // поворот экрана, под который разложен макет
    private ValueAnimator rotateAnimator;

    // поворот в системе на 180 градусов не меняет размер окна, поэтому слушаем и экран
    private final DisplayManager.DisplayListener rotationListener =
            new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int id) { }

                @Override
                public void onDisplayRemoved(int id) { }

                @Override
                public void onDisplayChanged(int id) {
                    syncRotation();
                }
            };
    private final Host host;
    private final float slop;

    private ValueAnimator openAnimator;
    private ValueAnimator contentAnimator;
    private ValueAnimator expandAnimator;
    private ValueAnimator stretchAnimator;
    private float contentTarget;
    private boolean expanded;
    // что сейчас развёрнуто
    private static final int CONNECTIVITY = 0, VPN_LIST = 1, RECORD = 2, OUTPUTS = 3, PRIVACY = 4, MIXER = 5,
            FLASHLIGHT = 6;
    private int panel = CONNECTIVITY;
    private final VpnApps vpnApps;
    private final Outputs outputs;
    private final Media media;
    private final Privacy privacy;
    private boolean closing;

    private float downX;
    private float downY;
    private boolean dragging;
    private VelocityTracker tracker;

    private final StatusReader status;
    private final Toggles toggles;
    private final Sliders sliders;
    private float sliderStart;
    private boolean onStack; // палец лёг на плеер, а плееров несколько
    private float pageStart;
    private ValueAnimator pageAnimator;
    private ValueAnimator liftAnimator;
    private Runnable afterClose; // выполнить, когда центр управления уже скрыт

    // кнопки громкости на корпусе двигают ползунок сразу, не дожидаясь опроса
    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // только ползунки: полное обновление на каждый шаг громкости тормозило жест
            sliders.read(painter);
            if (painter.mixExpand > 0) sliders.readMix(painter);
            invalidate();
        }
    };
    private final Runnable updateStatus = new Runnable() {
        @Override
        public void run() {
            if (painter.dragged < 0 && painter.mixDragged < 0 && painter.torchDragged < 0) refresh(); // под пальцем ничего тяжёлого
            postDelayed(this, STATUS_MS);
        }
    };

    private final Runnable powerHeld = this::armPower;
    private Runnable tileHeld; // что сделать, если палец не отпускать
    private ValueAnimator pressAnimator;
    private int mixButton = -1;  // на какую кнопку микшера лёг палец
    private int torchButton = -1;
    private float mixStartY;
    private float mixStartValue;
    private boolean powerPressed;
    private boolean powerArmed;    // удержали достаточно, меню откроется при отпускании
    private ValueAnimator powerSizeAnimator;
    private ValueAnimator powerAlphaAnimator;

    ControlCenterView(Context context, Host host) {
        super(context);
        this.host = host;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        status = new StatusReader(context);
        toggles = new Toggles(context);
        sliders = new Sliders(context);
        vpnApps = new VpnApps(context);
        outputs = new Outputs(context);
        media = new Media(context, painter, this::invalidate);
        privacy = new Privacy(context);
        Torch.watch(context);
        refresh();
    }

    private void refresh() {
        status.read(painter);
        readTorch();
        // наушники могли подключить, пока список открыт
        if (panel == OUTPUTS && painter.vpnExpand > 0) outputs.load(painter);
        painter.recording = SystemActions.isRecording();
        // открытый список не меняется под пальцем
        if (painter.privacyExpand <= 0) privacy.read(painter);
        if (isAttachedToWindow()) PrivacyDot.setHidden(getContext(), true);
        toggles.apply(painter); // только что нажатое не должно мигать обратно
        sliders.read(painter);
        if (painter.mixExpand > 0) sliders.readMix(painter);
        invalidate();
    }

    private void readTorch() {
        painter.torch = Torch.on;
        painter.torchMode = Torch.mode();
        painter.torchFront = Torch.hasFront();
        painter.torchDimmable = Torch.dimmable();
        for (int i = 0; i < 2; i++) {
            if (painter.torchDragged != i) painter.torchLevel[i] = Torch.shownLevel(i);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(updateStatus);
        media.start();
        PrivacyDot.setHidden(getContext(), true);
        getContext().getSystemService(DisplayManager.class)
                .registerDisplayListener(rotationListener, null);
        Torch.listener = () -> {
            readTorch();
            invalidate();
        };
        getContext().registerReceiver(volumeReceiver,
                new IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
                Context.RECEIVER_EXPORTED);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(updateStatus);
        removeCallbacks(powerHeld);
        releaseHold();
        media.stop();
        PrivacyDot.setHidden(getContext(), false);
        releaseSlider();
        releaseMix();
        Torch.listener = null;
        getContext().getSystemService(DisplayManager.class)
                .unregisterDisplayListener(rotationListener);
        getContext().unregisterReceiver(volumeReceiver);
        super.onDetachedFromWindow();
    }

    // ---- поворот ----

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        syncRotation();
        post(host::onResized);
    }

    private static float scaleFor(float w, float h) {
        return w > h
                ? Math.min(w / Painter.LAND_WIDTH, h / Painter.LAND_HEIGHT)
                : Math.min(w / Painter.WIDTH, h / Painter.HEIGHT);
    }

    /** Подстраивает макет под поворот экрана; если экран уже был другим, с анимацией. */
    private void syncRotation() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || getDisplay() == null) return;
        int now = Rotation.current(getDisplay());
        boolean wide = w > h;
        if (wide != (now % 2 == 1)) {
            if (rotation >= 0) return; // размер и поворот ещё не сошлись, ждём второго
            now = wide ? 1 : 0;
        }
        if (now == rotation) {
            layoutRotation(w, h);
            return;
        }
        int turn = (now - rotation + 4) % 4;
        boolean animate = rotation >= 0;

        // где половины сейчас на физическом экране, в пикселях новой ориентации
        float[] fromX = new float[Painter.PARTS], fromY = new float[Painter.PARTS];
        float fromAngle = 0, fromScale = 1;
        if (animate) {
            boolean wasWide = rotation % 2 == 1;
            int oldW = turn == 2 ? w : h, oldH = turn == 2 ? h : w;
            float oldScale = scaleFor(oldW, oldH);
            float left = (oldW - (wasWide ? Painter.LAND_WIDTH : Painter.WIDTH) * oldScale) / 2;
            float top = wasWide ? (oldH - Painter.LAND_HEIGHT * oldScale) / 2 : 0;
            for (int i = 0; i < Painter.PARTS; i++) {
                float x = left + painter.halfX[i] * oldScale;
                float y = top + painter.halfY[i] * oldScale;
                fromX[i] = turn == 1 ? y : turn == 3 ? oldH - y : oldW - x;
                fromY[i] = turn == 1 ? oldW - x : turn == 3 ? x : oldH - y;
            }
            fromAngle = painter.angle + (turn == 1 ? -90 : turn == 3 ? 90 : 180);
            fromScale = painter.halfScale * oldScale;
            stopGestures();
        }
        rotation = now;
        cancel(rotateAnimator);
        layoutRotation(w, h);
        if (!animate) return;

        float scale = scale();
        for (int i = 0; i < Painter.PARTS; i++) {
            fromX[i] = (fromX[i] - offset()) / scale;
            fromY[i] = (fromY[i] - offsetY()) / scale;
        }
        float startAngle = fromAngle, startScale = fromScale / scale;
        Setter setter = t -> {
            for (int i = 0; i < Painter.PARTS; i++) {
                painter.halfX[i] = mix(fromX[i], Painter.restX(i, rotation), t);
                painter.halfY[i] = mix(fromY[i], Painter.restY(i, rotation), t);
            }
            painter.angle = startAngle * (1 - t);
            painter.halfScale = mix(startScale, 1, t);
            painter.settled = t;
        };
        setter.set(0);
        rotateAnimator = ValueAnimator.ofFloat(0, 1);
        rotateAnimator.setStartDelay(ROTATE_DELAY_MS);
        rotateAnimator.setDuration(ROTATE_MS);
        rotateAnimator.setInterpolator(new DecelerateInterpolator(2));
        rotateAnimator.addUpdateListener(a -> {
            setter.set((float) a.getAnimatedValue());
            invalidate();
        });
        rotateAnimator.start();
    }

    private static float mix(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private void layoutRotation(int w, int h) {
        painter.landscape = rotation % 2 == 1;
        painter.viewW = w / scaleFor(w, h);
        painter.viewH = h / scaleFor(w, h);
        if (rotateAnimator == null || !rotateAnimator.isStarted()) {
            for (int i = 0; i < Painter.PARTS; i++) {
                painter.halfX[i] = Painter.restX(i, rotation);
                painter.halfY[i] = Painter.restY(i, rotation);
            }
            painter.angle = 0;
            painter.halfScale = 1;
            painter.settled = 1;
        }
        invalidate();
    }

    /** При повороте начатые жесты и развёрнутые плитки сбрасываются. */
    private void stopGestures() {
        releasePower();
        releaseHold();
        releaseSlider();
        releaseMix();
        if (tracker != null) {
            tracker.recycle();
            tracker = null;
        }
        dragging = false;
        onStack = false;
        painter.paging = false;
        cancel(pageAnimator);
        cancel(liftAnimator);
        painter.page = Math.round(painter.page);
        painter.lift = 0;
        if (closing) return;
        cancel(expandAnimator);
        expanded = false;
        painter.expand = 0;
        painter.vpnExpand = 0;
        painter.recExpand = 0;
        painter.privacyExpand = 0;
        painter.mixExpand = 0;
        painter.torchExpand = 0;
        if (contentTarget == 1) open(); // поворот мог прервать жест на полпути
    }

    float openAmount() {
        return painter.open;
    }

    boolean isClosing() {
        return closing;
    }

    // ---- управление извне (жест от статус-бара) ----

    /** Палец тянет: distance — путь от точки касания вниз, в пикселях. */
    void drag(float distance) {
        if (closing) return;
        cancel(openAnimator);
        cancel(stretchAnimator);
        float full = getResources().getDisplayMetrics().heightPixels * 0.24f;
        setOpen(Painter.clamp(distance / full));
        // окно может быть ещё не размечено, поэтому масштаб берём от ширины экрана
        float extra = Math.max(0, distance - full)
                / (Math.min(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels) / Painter.WIDTH);
        painter.stretch = (float) (60 * (1 - Math.exp(-extra / 260)));
        showContent(painter.open >= CONTENT_AT);
    }

    /** Палец отпущен: velocity — скорость по вертикали, пикс/с, вниз положительная. */
    void release(float velocity) {
        float fling = 250 * getResources().getDisplayMetrics().density;
        if (velocity < -fling || (velocity <= fling && painter.open < CONTENT_AT)) {
            close();
        } else {
            open();
        }
    }

    void open() {
        if (closing) return;
        showContent(true);
        openAnimator = run(openAnimator, painter.open, 1, OPEN_MS, new DecelerateInterpolator(2),
                this::setOpen);
        stretchAnimator = run(stretchAnimator, painter.stretch, 0, EXPAND_MS, ControlCenterView::spring,
                value -> painter.stretch = value);
    }

    void close() {
        if (closing) return;
        closing = true;
        releasePower();
        showContent(false);
        expanded = false;
        expandAnimator = run(expandAnimator, panelValue(), 0, OPEN_MS,
                new DecelerateInterpolator(2), this::setPanel);
        stretchAnimator = run(stretchAnimator, painter.stretch, 0, OPEN_MS,
                new DecelerateInterpolator(), value -> painter.stretch = value);
        openAnimator = run(openAnimator, painter.open, 0, OPEN_MS, new DecelerateInterpolator(),
                value -> {
                    setOpen(value);
                    if (value == 0) post(this::finishClose);
                });
    }

    private void finishClose() {
        if (afterClose != null) {
            // окна уже не будет, поэтому не через View.postDelayed
            new Handler(Looper.getMainLooper()).postDelayed(afterClose, SCREENSHOT_DELAY_MS);
            afterClose = null;
        }
        host.onClosed();
    }

    /** «Назад»: сначала сворачиваем плитку, потом закрываем всё. */
    void back() {
        if (expanded) setExpanded(false);
        else close();
    }

    private void setOpen(float value) {
        painter.open = value;
        host.onOpenChanged(value);
        invalidate();
    }

    private void showContent(boolean show) {
        float target = show ? 1 : 0;
        if (target == contentTarget) return;
        contentTarget = target;
        contentAnimator = run(contentAnimator, painter.content, target,
                show ? CONTENT_MS : OPEN_MS * 2 / 3, new DecelerateInterpolator(1.5f),
                value -> painter.content = value);
    }

    private void setExpanded(boolean value) {
        expanded = value;
        expandAnimator = run(expandAnimator, panelValue(),
                value ? 1 : 0, EXPAND_MS, ControlCenterView::spring, this::setPanel);
    }

    private float panelValue() {
        return panel == VPN_LIST || panel == OUTPUTS ? painter.vpnExpand
                : panel == RECORD ? painter.recExpand
                : panel == PRIVACY ? painter.privacyExpand
                : panel == MIXER ? painter.mixExpand
                : panel == FLASHLIGHT ? painter.torchExpand : painter.expand;
    }

    private void setPanel(float value) {
        if (panel == MIXER && !expanded && value < 0.02f) painter.volumePress = 0;
        if (panel == FLASHLIGHT && !expanded && value < 0.02f) painter.torchPress = 0;
        if (panel == VPN_LIST || panel == OUTPUTS) painter.vpnExpand = value;
        else if (panel == RECORD) painter.recExpand = value;
        else if (panel == PRIVACY) painter.privacyExpand = value;
        else if (panel == MIXER) painter.mixExpand = value;
        else if (panel == FLASHLIGHT) painter.torchExpand = value;
        else painter.expand = value;
    }

    private void openPanel(int which) {
        // прошлая плитка могла не успеть свернуться
        cancel(expandAnimator);
        painter.expand = 0;
        painter.vpnExpand = 0;
        painter.recExpand = 0;
        painter.privacyExpand = 0;
        painter.mixExpand = 0;
        painter.torchExpand = 0;
        if (which != MIXER) painter.volumePress = 0;
        if (which != FLASHLIGHT) painter.torchPress = 0;
        panel = which;
        if (which == MIXER) sliders.readMix(painter);
        if (which == VPN_LIST || which == OUTPUTS) painter.listIsOutputs = which == OUTPUTS;
        if (which == VPN_LIST) vpnApps.load(painter);
        if (which == OUTPUTS) outputs.load(painter);
        if (which == RECORD) Recorder.load(getContext(), painter);
        setExpanded(true);
    }

    // ---- кнопка питания ----

    private void pressPower() {
        powerPressed = true;
        powerSizeAnimator = run(powerSizeAnimator, painter.powerSize, 1, 260,
                ControlCenterView::spring, value -> painter.powerSize = value);
        powerAlphaAnimator = run(powerAlphaAnimator, painter.powerAlpha, 1, 150,
                new DecelerateInterpolator(), value -> painter.powerAlpha = value);
        postDelayed(powerHeld, POWER_HOLD_MS);
    }

    /** Отпустили: круг быстро сжимается и медленно тает. */
    private void releasePower() {
        removeCallbacks(powerHeld);
        if (!powerPressed) return;
        powerPressed = false;
        powerArmed = false;
        powerSizeAnimator = run(powerSizeAnimator, painter.powerSize, 0, 200,
                new DecelerateInterpolator(), value -> painter.powerSize = value);
        powerAlphaAnimator = run(powerAlphaAnimator, painter.powerAlpha, 0, 900,
                new DecelerateInterpolator(), value -> painter.powerAlpha = value);
    }

    /** Вибрация подсказывает, что палец можно поднимать. */
    private void armPower() {
        powerArmed = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    private boolean onPowerButton(MotionEvent event) {
        // кнопка переезжает вместе с поворотом, считаем от её центра
        return Painter.POWER.contains(
                Painter.homeX(Painter.POWER_PART) + toX(event.getX())
                        - painter.halfX[Painter.POWER_PART],
                Painter.homeY(Painter.POWER_PART) + toY(event.getY())
                        - painter.halfY[Painter.POWER_PART]);
    }

    // ---- удержание плиток ----

    private void holdTile(float x, float y) {
        Runnable action;
        if (Painter.onPlate(x, y)) {
            action = () -> openPanel(CONNECTIVITY);
        } else if (Painter.onButton(x, y, 0, 2)) {
            action = () -> openSettings(Settings.ACTION_VPN_SETTINGS);
        } else if (Painter.onButton(x, y, 1, 2)) {
            action = () -> openSettings("android.settings.ZEN_MODE_SETTINGS");
        } else if (Painter.onButton(x, y, 0, 5)) {
            action = this::openCalculator;
        } else if (Painter.onCapsule(x, y, 0, 4)) {
            action = () -> openApp(SHAZAM);
        } else if (Painter.onButton(x, y, 1, 5)) {
            action = () -> openSettings(Settings.ACTION_BATTERY_SAVER_SETTINGS);
        } else if (Painter.onButton(x, y, 2, 4)) {
            holdTorch();
            return;
        } else if (Painter.onButton(x, y, 3, 4)) {
            action = () -> openSettings(Settings.ACTION_SOUND_SETTINGS);
        } else if (Painter.onButton(x, y, 3, 5) && !SystemActions.isRecording()) {
            action = () -> {
                Context context = getContext();
                afterClose = () -> SystemActions.recordDialog(context);
                close();
            };
        } else if (Painter.onButton(x, y, 2, 5)) {
            action = () -> {
                afterClose = toggles::partialScreenshot;
                close();
            };
        } else {
            return;
        }
        hold(action);
    }

    /** Пока палец на ползунке громкости, тот понемногу растёт, потом раскрывается. */
    private void holdVolume() {
        hold(() -> {
            releaseSlider();
            openPanel(MIXER);
        });
        pressAnimator = run(pressAnimator, painter.volumePress, 1,
                ViewConfiguration.getLongPressTimeout(), new AccelerateInterpolator(),
                value -> painter.volumePress = value);
    }

    private void holdTorch() {
        hold(() -> {
            openPanel(FLASHLIGHT);
            RootLight.prepare(() -> { // яркость есть только с root
                if (Torch.listener != null) Torch.listener.run();
            });
        });
        pressAnimator = run(pressAnimator, painter.torchPress, 1,
                ViewConfiguration.getLongPressTimeout(), new AccelerateInterpolator(),
                value -> painter.torchPress = value);
    }

    private void hold(Runnable action) {
        tileHeld = () -> {
            tileHeld = null;
            // остаток касания уже ничего не делает, в том числе отпускание пальца
            if (tracker != null) {
                tracker.recycle();
                tracker = null;
            }
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            action.run();
        };
        postDelayed(tileHeld, ViewConfiguration.getLongPressTimeout());
    }

    private void releaseHold() {
        if (tileHeld == null) return;
        removeCallbacks(tileHeld);
        tileHeld = null;
        // палец убрали раньше: увеличенная плитка возвращается
        cancel(pressAnimator);
        float volume = painter.volumePress, torch = painter.torchPress;
        if (volume > 0 || torch > 0) {
            pressAnimator = run(pressAnimator, 1, 0, 180, new DecelerateInterpolator(), value -> {
                painter.volumePress = volume * value;
                painter.torchPress = torch * value;
            });
        }
    }

    private void openSettings(String action) {
        SystemActions.launch(getContext(), new Intent(action));
        close();
    }

    // ---- ползунки ----

    /** Пока палец на ползунке, жест целиком принадлежит ему. */
    private void dragSlider(MotionEvent event) {
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_MOVE
                || Math.hypot(event.getRawX() - downX, event.getRawY() - downY) > slop) {
            releaseHold(); // палец повёл ползунок или отпустил: это не удержание
        }
        if (action == MotionEvent.ACTION_MOVE) {
            // как на iPhone: значение меняется на пройденный путь, а не прыгает под палец
            float path = (event.getRawY() - downY) / (Painter.SLIDER_HEIGHT * scale());
            float value = Painter.clamp(sliderStart - path);
            painter.sliders[painter.dragged] = value;
            sliders.set(painter.dragged, value, false);
            invalidate();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            releaseSlider();
        }
    }

    private void releaseSlider() {
        if (painter.dragged < 0) return;
        sliders.set(painter.dragged, painter.sliders[painter.dragged], true);
        painter.dragged = -1;
    }

    // ---- микшер ----

    private void dragMix(MotionEvent event) {
        int action = event.getActionMasked();
        int slider = painter.mixDragged;
        if (action == MotionEvent.ACTION_MOVE) {
            // в точках макета: в альбомной панель уменьшена, и путь считается по ней
            float path = (layout(event.getX(), event.getY())[1] - mixStartY)
                    / Painter.MIX_SLIDER_HEIGHT;
            float value = Painter.clamp(mixStartValue - path);
            if (slider == 0) {
                painter.sliders[Painter.VOLUME] = value;
                sliders.set(Painter.VOLUME, value, false);
            } else {
                painter.mixLevels[slider - 1] = value;
                sliders.setMix(slider, value);
            }
            invalidate();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            releaseMix();
        }
    }

    private void releaseMix() {
        painter.mixDragged = -1;
        painter.torchDragged = -1;
    }

    // ---- фонарик ----

    private void dragTorch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE) {
            float path = (layout(event.getX(), event.getY())[1] - mixStartY)
                    / Painter.TORCH_HEIGHT;
            float value = mixStartValue - path;
            int which = painter.torchDragged;
            boolean zones = painter.torchDimmable && which == Torch.MAIN; // есть красная зона
            if (zones) value = sticky(mixStartValue, value);
            boolean red = painter.torchLevel[which] > Painter.TORCH_SPLIT + 0.001f;
            value = Painter.clamp(value);
            painter.torchLevel[which] = value;
            if (zones && red != value > Painter.TORCH_SPLIT + 0.001f) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            Torch.setLevel(getContext(), which, value);
            invalidate();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            releaseMix();
            readTorch();
            invalidate();
        }
    }

    /** На границе красной зоны ползунок задерживается: палец надо довести чуть дальше. */
    private static float sticky(float start, float value) {
        float hold = 0.13f, split = Painter.TORCH_SPLIT;
        if (start <= split + 0.001f) {
            return value <= split ? value : Math.max(split, value - hold);
        }
        return value >= split ? value : Math.min(split, value + hold);
    }

    private void tapTorch(float x, float y) {
        int button = Painter.torchButtonAt(x, y);
        if (button < 0) {
            setExpanded(false);
        } else if (button == torchButton && (button == Torch.MAIN || Torch.hasFront())) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            Torch.choose(getContext(), button);
            readTorch();
            invalidate();
        }
    }

    private void tapMixer(float x, float y) {
        int button = Painter.mixButtonAt(x, y);
        if (button < 0) {
            setExpanded(false);
        } else if (button != mixButton) {
            return;
        } else if (button == Painter.MIX_RINGER) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            toggles.nextRinger(painter);
            invalidate();
        } else if (button == Painter.MIX_DND) {
            toggle(Painter.DND);
        } else {
            openSettings(Settings.ACTION_SOUND_SETTINGS);
        }
    }

    // ---- пролистывание плееров ----

    private void startPaging(float rawY) {
        cancel(pageAnimator);
        painter.paging = true;
        downY = rawY; // чтобы карточка не прыгнула на порог касания
        pageStart = painter.page;
        liftAnimator = run(liftAnimator, painter.lift, 1, 180, new DecelerateInterpolator(),
                value -> painter.lift = value);
    }

    private void dragPage(float dy) {
        float page = pageStart - dy / Painter.pagePitch();
        float last = painter.tracks.length - 1;
        // за краем тянется всё туже
        if (page < 0) page = -rubber(-page);
        else if (page > last) page = last + rubber(page - last);
        painter.page = page;
        invalidate();
    }

    private static float rubber(float over) {
        return (float) (0.3 * (1 - Math.exp(-over * 2)));
    }

    /** Доезжает до ближайшей карточки или, при взмахе, до следующей. */
    private void releasePage(float velocity, float fling) {
        painter.paging = false;
        int target = Math.round(painter.page);
        if (velocity < -fling) target = (int) Math.floor(painter.page) + 1;
        else if (velocity > fling) target = (int) Math.ceil(painter.page) - 1;
        target = Math.max(0, Math.min(target, painter.tracks.length - 1));
        pageAnimator = run(pageAnimator, painter.page, target, 320,
                new DecelerateInterpolator(2), value -> painter.page = value);
        // карточка разворачивается обратно, когда уже почти доехала
        cancel(liftAnimator);
        liftAnimator = ValueAnimator.ofFloat(painter.lift, 0);
        liftAnimator.setStartDelay(250);
        liftAnimator.setDuration(250);
        liftAnimator.addUpdateListener(a -> {
            painter.lift = (float) a.getAnimatedValue();
            invalidate();
        });
        liftAnimator.start();
    }

    // ---- жесты внутри центра управления ----

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (closing) return true;
        if (painter.dragged >= 0) {
            dragSlider(event);
            return true;
        }
        if (painter.mixDragged >= 0) {
            dragMix(event);
            return true;
        }
        if (painter.torchDragged >= 0) {
            dragTorch(event);
            return true;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getRawX();
                downY = event.getRawY();
                dragging = false;
                onStack = false;
                if (expanded && panel == FLASHLIGHT) {
                    float[] at = layout(event.getX(), event.getY());
                    torchButton = Painter.torchButtonAt(at[0], at[1]);
                    int slider = Painter.torchSliderAt(at[0], at[1]);
                    if (slider >= 0 && (slider == Torch.MAIN || Torch.hasFront())) {
                        painter.torchDragged = slider;
                        mixStartY = at[1];
                        mixStartValue = painter.torchLevel[slider];
                        break;
                    }
                }
                if (expanded && panel == MIXER) {
                    float[] at = layout(event.getX(), event.getY());
                    mixButton = Painter.mixButtonAt(at[0], at[1]);
                    int slider = Painter.mixSliderAt(at[0], at[1]);
                    if (slider >= 0) {
                        painter.mixDragged = slider;
                        mixStartY = at[1];
                        mixStartValue = slider == 0 ? painter.sliders[Painter.VOLUME]
                                : painter.mixLevels[slider - 1];
                        break;
                    }
                }
                if (!expanded && painter.content > 0.9f) {
                    float[] at = layout(event.getX(), event.getY());
                    onStack = painter.tracks.length > 1 && Painter.onPlayer(at[0], at[1]);
                    int slider = Painter.sliderAt(at[0], at[1]);
                    if (slider >= 0) {
                        painter.dragged = slider;
                        sliderStart = painter.sliders[slider];
                        if (slider == Painter.VOLUME) holdVolume();
                        break;
                    }
                }
                tracker = VelocityTracker.obtain();
                tracker.addMovement(event);
                if (!expanded && painter.content > 0.9f && onPowerButton(event)) {
                    pressPower();
                }
                if (!expanded && painter.content > 0.9f && painter.settled >= 1) {
                    float[] at = layout(event.getX(), event.getY());
                    holdTile(at[0], at[1]);
                }
                break;
            case MotionEvent.ACTION_MOVE: {
                if (tracker == null) break;
                tracker.addMovement(event);
                float dy = event.getRawY() - downY;
                if (Math.hypot(event.getRawX() - downX, dy) > slop) releaseHold();
                // вертикальное движение по плееру листает плееры, а не закрывает
                if (onStack && !painter.paging && Math.abs(dy) > slop
                        && Math.abs(dy) > Math.abs(event.getRawX() - downX)) {
                    startPaging(event.getRawY());
                    dy = 0;
                }
                if (painter.paging) {
                    dragPage(dy / scale());
                    break;
                }
                // сдвинул палец — кнопка отменяется и уже не сработает
                if (powerPressed && (Math.hypot(event.getRawX() - downX, dy) > slop
                        || !onPowerButton(event))) {
                    releasePower();
                }
                // в развёрнутом окне считается сдвиг в любую сторону
                float moved = expanded
                        ? (float) Math.hypot(event.getRawX() - downX, dy) : Math.abs(dy);
                if (!dragging && moved > slop) {
                    dragging = true;
                }
                if (dragging && !expanded) {
                    cancel(openAnimator);
                    cancel(stretchAnimator);
                    float full = getHeight() * 0.35f;
                    setOpen(Painter.clamp(1 + Math.min(0, dy) / full));
                    float extra = Math.max(0, dy) / scale();
                    painter.stretch = (float) (60 * (1 - Math.exp(-extra / 260)));
                    showContent(painter.open >= 0.7f);
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (tracker == null) break;
                tracker.addMovement(event);
                tracker.computeCurrentVelocity(1000);
                float velocity = tracker.getYVelocity();
                tracker.recycle();
                tracker = null;
                float fling = 250 * getResources().getDisplayMetrics().density;
                // меню открывается только если палец поднят на кнопке после удержания
                boolean openMenu = powerArmed
                        && event.getActionMasked() == MotionEvent.ACTION_UP
                        && onPowerButton(event);
                releasePower();
                releaseHold();
                if (painter.paging) {
                    releasePage(velocity, fling);
                } else if (openMenu) {
                    host.onPowerMenu();
                } else if (expanded) {
                    float[] at = layout(event.getX(), event.getY());
                    float x = at[0];
                    float y = at[1];
                    int row = Painter.rowAt(x, y,
                            panel == VPN_LIST || panel == OUTPUTS
                                    ? painter.vpnRows() : Painter.AIRPLANE + 1);
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        // свайпов тут нет: после сдвига пальца окно просто закрывается
                        if (panel == FLASHLIGHT) {
                            if (dragging) setExpanded(false);
                            else tapTorch(x, y);
                        } else if (panel == MIXER) {
                            if (dragging) setExpanded(false);
                            else tapMixer(x, y);
                        } else if (dragging || panel == PRIVACY) {
                            setExpanded(false);
                        } else if (panel == RECORD) {
                            tapRecord(x, y);
                        } else if (row < 0) {
                            setExpanded(false);
                        } else if (panel == OUTPUTS) {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            outputs.select(row);
                            painter.listSelected = row;
                            invalidate();
                        } else if (panel == VPN_LIST) {
                            vpnApps.open(row);
                            close();
                        } else {
                            toggle(row);
                        }
                    }
                } else if (dragging) {
                    if (velocity < -fling || painter.open < 0.7f) close();
                    else open();
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    tap(event.getX(), event.getY());
                }
                break;
            }
            default:
                break;
        }
        return true;
    }

    private void tap(float px, float py) {
        float[] at = layout(px, py);
        float x = at[0];
        float y = at[1];
        if (painter.content <= 0.9f || painter.settled < 1) return;
        int icon = Painter.iconAt(x, y);
        // значок не принадлежит половинам, поэтому по координатам холста
        if (painter.onPill(toX(px), toY(py))) {
            openPanel(PRIVACY);
        } else if (icon >= 0) {
            toggle(icon);
        } else if (Painter.CLUSTER.contains(x, y)) {
            openPanel(CONNECTIVITY);
        } else if (Painter.playerAt(x, y) >= 0) {
            player(Painter.playerAt(x, y));
        } else if (Painter.onButton(x, y, 0, 2)) {
            if (painter.vpn) toggle(Painter.VPN);
            else openPanel(VPN_LIST);
        } else if (Painter.onButton(x, y, 1, 2)) {
            toggle(Painter.DND);
        } else if (Painter.onButton(x, y, 2, 4)) {
            toggle(Painter.TORCH);
        } else if (Painter.onButton(x, y, 0, 5)) {
            openCalculator();
        } else if (Painter.onButton(x, y, 1, 5)) {
            toggle(Painter.SAVER);
        } else if (Painter.onButton(x, y, 2, 5)) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            afterClose = toggles::screenshot;
            close();
        } else if (Painter.onButton(x, y, 3, 5)) {
            record();
        } else if (Painter.onCapsule(x, y, 0, 4)) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            Context context = getContext();
            afterClose = () -> SystemActions.shazam(context);
            close();
        } else if (Painter.onButton(x, y, 3, 4)) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            toggles.nextRinger(painter);
            invalidate();
        } else if (y > 640) {
            close(); // нажатие по пустому месту внизу
        }
    }

    /** Идущую запись останавливает, иначе открывает окно с настройками. */
    private void record() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        if (SystemActions.isRecording()) {
            SystemActions.stopRecording();
            painter.recording = false;
            invalidate();
        } else {
            openPanel(RECORD);
        }
    }

    private void tapRecord(float x, float y) {
        int row = Painter.recAt(x, y);
        if (row < 0 || row == Painter.REC_CANCEL) {
            setExpanded(false);
            return;
        }
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        if (row == Painter.REC_START) {
            Recorder.save(getContext(), painter);
            Context context = getContext();
            boolean[] options = painter.recOptions.clone();
            int source = painter.recSource;
            afterClose = () -> Recorder.start(context, options, source);
            close();
            return;
        }
        if (row == Painter.REC_AUDIO && !Painter.onRecSwitch(x)) {
            // выбор источника заодно включает звук, как в системном окне
            if (painter.recOptions[row]) painter.recSource = (painter.recSource + 1) % 3;
            painter.recOptions[row] = true;
        } else {
            painter.recOptions[row] = !painter.recOptions[row];
        }
        Recorder.save(getContext(), painter);
        invalidate();
    }

    private void player(int button) {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        if (button == Painter.PLAYER_OUTPUT) openPanel(OUTPUTS);
        else if (button == Painter.PLAYER_PREV) media.previous();
        else if (button == Painter.PLAYER_NEXT) media.next();
        else media.playPause();
        invalidate();
    }

    private void openCalculator() {
        openApp(CALCULATOR);
    }

    private void openApp(String name) {
        Intent intent = getContext().getPackageManager().getLaunchIntentForPackage(name);
        if (intent == null) {
            XposedBridge.log("MyControlCenter: " + name + " is not installed");
            return;
        }
        SystemActions.launch(getContext(), intent);
        close();
    }

    private void toggle(int item) {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        toggles.toggle(painter, item);
        invalidate();
    }

    // пиксели окна в координаты макета
    private float toX(float px) {
        return (px - offset()) / scale();
    }

    private float toY(float py) {
        return (py - offsetY()) / scale();
    }

    // точка окна в координатах книжного макета, где бы ни лежала половина
    private float[] layout(float px, float py) {
        return painter.toLayout(toX(px), toY(py), expanded);
    }

    // ---- отрисовка ----

    private float scale() {
        return scaleFor(getWidth(), getHeight());
    }

    private float offset() {
        float width = painter.landscape ? Painter.LAND_WIDTH : Painter.WIDTH;
        return (getWidth() - width * scale()) / 2;
    }

    private float offsetY() {
        return painter.landscape ? (getHeight() - Painter.LAND_HEIGHT * scale()) / 2 : 0;
    }

    /** Плитки за списком «Конфиденциальность»: чуть меньше, размытые и затемнённые. */
    private void drawBlurred(Canvas canvas, float amount) {
        blurred.setPosition(0, 0, getWidth(), getHeight());
        Canvas inner = blurred.beginRecording();
        float back = 1 - 0.04f * amount;
        inner.scale(back, back, getWidth() / 2f, getHeight() / 2f);
        inner.translate(offset(), offsetY());
        inner.scale(scale(), scale());
        painter.drawContent(inner);
        blurred.endRecording();
        float radius = BLUR_CONTENT_DP * getResources().getDisplayMetrics().density * amount;
        blurred.setRenderEffect(RenderEffect.createBlurEffect(Math.max(0.1f, radius),
                Math.max(0.1f, radius), Shader.TileMode.DECAL));
        canvas.drawRenderNode(blurred);
        canvas.drawColor(Math.round(255 * CONTENT_DIM * amount) << 24);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // старую раскладку в окне новой ориентации рисовать нельзя
        if (rotation >= 0 && painter.landscape != (getWidth() > getHeight())) syncRotation();
        float dim = SCRIM * painter.open + EXPANDED_SCRIM * Painter.clamp(painter.unfolded());
        canvas.drawColor(Math.round(255 * dim) << 24);
        canvas.save();
        canvas.translate(offset(), offsetY());
        canvas.scale(scale(), scale());
        painter.now = SystemClock.uptimeMillis();
        painter.animating = false;
        float privacyShown = Painter.clamp(painter.privacyExpand);
        if (privacyShown > 0 && canvas.isHardwareAccelerated()) {
            canvas.restore();
            drawBlurred(canvas, privacyShown);
            canvas.save();
            canvas.translate(offset(), offsetY());
            canvas.scale(scale(), scale());
        } else {
            painter.drawContent(canvas);
        }
        painter.drawPrivacy(canvas);
        canvas.restore();
        if (painter.animating) postInvalidateOnAnimation();
    }

    // ---- служебное ----

    private interface Setter {
        void set(float value);
    }

    private ValueAnimator run(ValueAnimator old, float from, float to, int duration,
            TimeInterpolator interpolator, Setter setter) {
        cancel(old);
        ValueAnimator animator = ValueAnimator.ofFloat(from, to);
        animator.setDuration(duration);
        animator.setInterpolator(interpolator);
        animator.addUpdateListener(a -> {
            setter.set((float) a.getAnimatedValue());
            invalidate();
        });
        animator.start();
        return animator;
    }

    private static void cancel(ValueAnimator animator) {
        if (animator != null) animator.cancel();
    }

    /** Пружина с лёгким перелётом. */
    private static float spring(float t) {
        if (t >= 1) return 1;
        return (float) (1 - Math.exp(-7 * t) * (Math.cos(5 * t) + 1.4 * Math.sin(5 * t)));
    }
}
