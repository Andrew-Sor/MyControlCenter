package my.power.menu;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.view.Window;
import android.view.WindowManager;

/** Полноэкранное окно поверх всего, в том числе экрана блокировки. */
final class PowerMenuDialog extends Dialog {

    // скрытый тип окна TYPE_VOLUME_OVERLAY, у SystemUI есть на него права
    private static final int WINDOW_TYPE = 2020;

    PowerMenuDialog(Context context, PowerActions actions) {
        super(context, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);

        setContentView(new PowerMenuView(getContext(), actions, this::dismiss));
        setOnDismissListener(d -> actions.onHidden());

        Window window = getWindow();
        window.setType(WINDOW_TYPE);
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT);
        window.setBackgroundDrawable(new ColorDrawable(0xCC000000));
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
    }
}
