package my.control.center;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.provider.Settings;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import java.util.List;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Читает состояние системы для строки статуса. Права даёт процесс SystemUI. */
final class StatusReader {

    private final Context context;

    StatusReader(Context context) {
        this.context = context;
    }

    void read(Painter out) {
        // каждый блок отдельно: сбой одного значка не должен ломать остальные
        safely(() -> readSims(out));
        safely(() -> out.saver =
                context.getSystemService(PowerManager.class).isPowerSaveMode());
        safely(() -> {
            TelephonyManager phone = context.getSystemService(TelephonyManager.class);
            out.dataOn = phone.createForSubscriptionId(
                    SubscriptionManager.getDefaultDataSubscriptionId()).isDataEnabled();
        });
        safely(() -> out.wifiOn =
                context.getSystemService(WifiManager.class).isWifiEnabled());
        safely(() -> readNetworks(out));
        safely(() -> readBattery(out));
        safely(() -> out.airplane = Settings.Global.getInt(context.getContentResolver(),
                Settings.Global.AIRPLANE_MODE_ON, 0) != 0);
        safely(() -> out.location =
                context.getSystemService(LocationManager.class).isLocationEnabled());
        safely(() -> {
            BluetoothAdapter adapter =
                    context.getSystemService(BluetoothManager.class).getAdapter();
            out.bluetooth = adapter != null && adapter.isEnabled();
        });
        safely(() -> out.hotspot = (boolean) XposedHelpers.callMethod(
                context.getSystemService(WifiManager.class), "isWifiApEnabled"));
        safely(() -> {
            int filter = context.getSystemService(NotificationManager.class)
                    .getCurrentInterruptionFilter();
            out.dnd = filter != NotificationManager.INTERRUPTION_FILTER_ALL
                    && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
        });
        // «внутренний» режим звонка не меняется от «Не беспокоить», в отличие от обычного;
        // вибрация тоже считается беззвучным режимом
        safely(() -> {
            out.ringer = (int) XposedHelpers.callMethod(
                    context.getSystemService(AudioManager.class), "getRingerModeInternal");
            out.silent = out.ringer != AudioManager.RINGER_MODE_NORMAL;
        });
        safely(() -> out.alarm =
                context.getSystemService(AlarmManager.class).getNextAlarmClock() != null);
    }

    private void readSims(Painter out) {
        List<SubscriptionInfo> list = context.getSystemService(SubscriptionManager.class)
                .getActiveSubscriptionInfoList();
        if (list == null || list.isEmpty()) {
            out.sims = new int[0];
            out.carrier = "Нет SIM";
            return;
        }
        TelephonyManager phone = context.getSystemService(TelephonyManager.class);
        int dataSim = SubscriptionManager.getDefaultDataSubscriptionId();
        int[] levels = new int[list.size()];
        String carrier = null;
        for (int i = 0; i < levels.length; i++) {
            int id = list.get(i).getSubscriptionId();
            TelephonyManager sim = phone.createForSubscriptionId(id);
            SignalStrength strength = sim.getSignalStrength();
            levels[i] = strength == null ? 0 : strength.getLevel();
            // подписываем оператора той SIM, через которую идёт интернет
            if (carrier == null || id == dataSim) carrier = sim.getNetworkOperatorName();
        }
        out.sims = levels;
        out.carrier = carrier == null ? "" : carrier;
    }

    @SuppressWarnings("deprecation")
    private void readNetworks(Painter out) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        boolean wifi = false;
        boolean vpn = false;
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps == null) continue;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpn = true;
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true;
        }
        out.vpn = vpn;
        if (!wifi) {
            out.wifi = -1;
            out.wifiName = "";
            return;
        }
        WifiManager wifiManager = context.getSystemService(WifiManager.class);
        WifiInfo info = wifiManager.getConnectionInfo();
        String name = info.getSSID().replace("\"", "");
        out.wifiName = name.startsWith("<") ? "" : name; // <unknown ssid>
        int level = wifiManager.calculateSignalLevel(info.getRssi());
        float part = level / (float) wifiManager.getMaxSignalLevel();
        out.wifi = part > 0.6f ? 3 : part > 0.3f ? 2 : 1;
    }

    private void readBattery(Painter out) {
        // «липкое» объявление: без приёмника сразу возвращается последнее значение
        Intent state = context.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (state == null) return;
        int level = state.getIntExtra(BatteryManager.EXTRA_LEVEL, 0);
        int scale = state.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int status = state.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
        out.battery = level * 100 / Math.max(scale, 1);
        out.charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || (status == BatteryManager.BATTERY_STATUS_FULL
                && state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
    }

    private static void safely(Runnable block) {
        try {
            block.run();
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }
}
