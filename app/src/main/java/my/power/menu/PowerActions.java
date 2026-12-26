package my.power.menu;

import de.robv.android.xposed.XposedHelpers;

/** Обёртка над системным GlobalActionsManager. */
final class PowerActions {

    private final Object manager;

    PowerActions(Object manager) {
        this.manager = manager;
    }

    // Без этого вызова система через несколько секунд решит, что меню не открылось,
    // и покажет запасное
    void onShown() {
        XposedHelpers.callMethod(manager, "onGlobalActionsShown");
    }

    void onHidden() {
        XposedHelpers.callMethod(manager, "onGlobalActionsHidden");
    }

    void shutdown() {
        XposedHelpers.callMethod(manager, "shutdown");
    }

    void reboot() {
        XposedHelpers.callMethod(manager, "reboot", false); // false = не в safe mode
    }
}
