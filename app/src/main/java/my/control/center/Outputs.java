package my.control.center;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Устройства вывода звука и переключение между ними. */
final class Outputs {

    private static final int ROLE_OUTPUT = 2; // AudioDeviceAttributes.ROLE_OUTPUT
    private static final int ACTIVE_AUDIO = 0; // BluetoothAdapter.ACTIVE_DEVICE_AUDIO

    // тип устройства, которое мы закрепили за медиазвуком, или 0
    private static int preferred;
    private static boolean watching;

    private static final class Output {
        final String name;
        final String icon;
        final int type;
        final String address;
        final BluetoothDevice bluetooth;

        Output(String name, String icon, int type, String address, BluetoothDevice bluetooth) {
            this.name = name;
            this.icon = icon;
            this.type = type;
            this.address = address;
            this.bluetooth = bluetooth;
        }
    }

    private final Context context;
    private final AudioManager audio;
    private final List<Output> list = new ArrayList<>();

    Outputs(Context context) {
        this.context = context;
        audio = context.getSystemService(AudioManager.class);
        watch(context.getApplicationContext());
    }

    /** Заполняет список для развёрнутой плитки. */
    void load(Painter painter) {
        list.clear();
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = device.getType();
            String name, icon = "headphones";
            if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                name = "Телефон";
                icon = "phone";
            } else if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
                name = "Проводные наушники";
            } else if (type == AudioDeviceInfo.TYPE_USB_HEADSET
                    || type == AudioDeviceInfo.TYPE_USB_DEVICE) {
                name = "USB: " + device.getProductName();
            } else {
                continue;
            }
            list.add(new Output(name, icon, type, device.getAddress(), null));
        }
        addBluetooth();

        String[] names = new String[list.size()];
        String[] icons = new String[list.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = list.get(i).name;
            icons[i] = list.get(i).icon;
        }
        painter.listNames = names;
        painter.listIcons = icons;
        painter.listImages = null;
        painter.listSelected = current();
    }

    // система показывает в устройствах только активный Bluetooth, поэтому берём подключённые
    private void addBluetooth() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return;
            for (BluetoothDevice device : adapter.getBondedDevices()) {
                BluetoothClass type = device.getBluetoothClass();
                if (type == null
                        || type.getMajorDeviceClass() != BluetoothClass.Device.Major.AUDIO_VIDEO
                        || !(Boolean) XposedHelpers.callMethod(device, "isConnected")) {
                    continue;
                }
                String name = device.getAlias() != null ? device.getAlias() : device.getName();
                list.add(new Output(name, "headphones", AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                        device.getAddress(), device));
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static AudioAttributes media() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
    }

    /** Строка устройства, в которое сейчас идёт медиазвук, или -1. */
    private int current() {
        try {
            List<?> routed = (List<?>) XposedHelpers.callMethod(
                    audio, "getAudioDevicesForAttributes", media());
            if (routed.isEmpty()) return -1;
            int type = (Integer) XposedHelpers.callMethod(routed.get(0), "getType");
            String address = (String) XposedHelpers.callMethod(routed.get(0), "getAddress");
            int sameType = -1;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).type != type) continue;
                if (list.get(i).address.equalsIgnoreCase(address)) return i;
                sameType = i;
            }
            return sameType;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return -1;
        }
    }

    void select(int row) {
        if (row < 0 || row >= list.size()) return;
        Output output = list.get(row);
        try {
            if (output.bluetooth == null) {
                prefer(audio, output);
                return;
            }
            prefer(audio, null);
            XposedHelpers.callMethod(BluetoothAdapter.getDefaultAdapter(), "setActiveDevice",
                    output.bluetooth, ACTIVE_AUDIO);
            // устройство становится активным не сразу
            new Handler(Looper.getMainLooper()).postDelayed(() -> prefer(audio, output), 700);
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    /** Закрепляет медиазвук за устройством, null снимает закрепление. */
    private static void prefer(AudioManager audio, Output output) {
        try {
            Class<?> strategies = XposedHelpers.findClass(
                    "android.media.audiopolicy.AudioProductStrategy", null);
            for (Object strategy : (List<?>) XposedHelpers.callStaticMethod(
                    strategies, "getAudioProductStrategies")) {
                if (!(Boolean) XposedHelpers.callMethod(
                        strategy, "supportsAudioAttributes", media())) {
                    continue;
                }
                if (output == null) {
                    XposedHelpers.callMethod(audio, "removePreferredDeviceForStrategy", strategy);
                    preferred = 0;
                } else {
                    Object device = XposedHelpers.newInstance(XposedHelpers.findClass(
                            "android.media.AudioDeviceAttributes", null),
                            ROLE_OUTPUT, output.type, output.address);
                    preferred = output.type;
                    XposedHelpers.callMethod(
                            audio, "setPreferredDeviceForStrategy", strategy, device);
                }
                return;
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    // подключили что-то новое: звук должен уйти туда сам, как обычно
    private static void watch(Context context) {
        if (watching) return;
        watching = true;
        AudioManager audio = context.getSystemService(AudioManager.class);
        audio.registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
                if (preferred == 0) return;
                for (AudioDeviceInfo device : added) {
                    if (device.isSink() && device.getType() != preferred) {
                        prefer(audio, null);
                        return;
                    }
                }
            }
        }, new Handler(Looper.getMainLooper()));
    }
}
