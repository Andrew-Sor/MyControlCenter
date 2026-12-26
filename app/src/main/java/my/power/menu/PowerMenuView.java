package my.power.menu;

import android.content.Context;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;

/** Временный интерфейс. Здесь будут слайдеры. */
final class PowerMenuView extends LinearLayout {

    PowerMenuView(Context context, PowerActions actions, Runnable close) {
        super(context);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);

        addButton("Выключить", actions::shutdown);
        addButton("Перезагрузить", actions::reboot);
        addButton("Отмена", close);
    }

    private void addButton(String text, Runnable action) {
        Button button = new Button(getContext());
        button.setText(text);
        button.setOnClickListener(v -> action.run());
        addView(button, new LayoutParams(dp(220), dp(56)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
