package org.antigem.hearnear;

import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Helpers for finding safe audio outputs (wired or Bluetooth earphones) and
 * the phone's own built-in microphone. Phone speakers are never valid outputs.
 */
final class AudioRoute {
    static final int KIND_NONE = 0;
    static final int KIND_WIRED = 1;
    static final int KIND_BLUETOOTH = 2;

    private AudioRoute() { }

    static final class Output {
        final AudioDeviceInfo device;
        final String key;
        final String label;
        final int kind;

        Output(AudioDeviceInfo device, String key, String label, int kind) {
            this.device = device;
            this.key = key;
            this.label = label;
            this.kind = kind;
        }
    }

    static boolean isWiredOutputType(int type) {
        if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                || type == AudioDeviceInfo.TYPE_USB_HEADSET
                || type == AudioDeviceInfo.TYPE_USB_DEVICE
                || type == AudioDeviceInfo.TYPE_USB_ACCESSORY
                || type == AudioDeviceInfo.TYPE_LINE_ANALOG
                || type == AudioDeviceInfo.TYPE_LINE_DIGITAL
                || type == AudioDeviceInfo.TYPE_AUX_LINE) {
            return true;
        }
        return false;
    }

    /** True for any Bluetooth output, including routes only used for verification. */
    static boolean isWirelessOutputType(int type) {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= 31) {
            if (type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    || type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                    || type == 30 /* TYPE_BLE_BROADCAST */) {
                return true;
            }
        }
        return false;
    }

    /** Bluetooth outputs that make sense as personal listening targets. */
    static boolean isBluetoothSelectableType(int type) {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= 31) {
            return type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER;
        }
        return false;
    }

    static boolean isSafeOutputType(int type) {
        return isWiredOutputType(type) || isWirelessOutputType(type);
    }

    static int kindOf(int type) {
        if (isWiredOutputType(type)) {
            return KIND_WIRED;
        }
        if (isWirelessOutputType(type)) {
            return KIND_BLUETOOTH;
        }
        return KIND_NONE;
    }

    static boolean isHeadsetMicType(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
                return true;
            default:
                return false;
        }
    }

    /** Stable-enough key across reconnects: type plus product name. */
    static String keyOf(AudioDeviceInfo device) {
        if (device == null) {
            return "";
        }
        return device.getType() + "|" + cleanProductName(device);
    }

    static String labelOf(AudioDeviceInfo device) {
        if (device == null) {
            return "";
        }
        String product = cleanProductName(device);
        switch (device.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC:
                return "Phone microphone";
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
                return "Phone speaker";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                return product.isEmpty() ? "Wired headset" : product;
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                return product.isEmpty() ? "Wired earphones" : product;
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY:
                return product.isEmpty() ? "USB-C earphones" : product;
            case AudioDeviceInfo.TYPE_LINE_ANALOG:
            case AudioDeviceInfo.TYPE_LINE_DIGITAL:
            case AudioDeviceInfo.TYPE_AUX_LINE:
                return product.isEmpty() ? "Wired audio output" : product;
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                return product.isEmpty() ? "Bluetooth earbuds" : product;
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
            case AudioDeviceInfo.TYPE_BLE_SPEAKER:
                return product.isEmpty() ? "Bluetooth earbuds" : product;
            default:
                return product.isEmpty() ? "Audio device" : product;
        }
    }

    private static String cleanProductName(AudioDeviceInfo device) {
        CharSequence product = device.getProductName();
        if (product == null) {
            return "";
        }
        String s = product.toString().trim();
        // Some devices report a generic "Bluetooth" product name.
        if (s.equalsIgnoreCase("bluetooth")) {
            return "";
        }
        return s;
    }

    private static int score(int type) {
        if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET) {
            return 100;
        }
        if (type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
            return 98;
        }
        if (type == AudioDeviceInfo.TYPE_USB_HEADSET) {
            return 96;
        }
        if (type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_ACCESSORY) {
            return 90;
        }
        if (type == AudioDeviceInfo.TYPE_LINE_ANALOG || type == AudioDeviceInfo.TYPE_LINE_DIGITAL
                || type == AudioDeviceInfo.TYPE_AUX_LINE) {
            return 80;
        }
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
            return 60;
        }
        if (Build.VERSION.SDK_INT >= 31 && (type == AudioDeviceInfo.TYPE_BLE_HEADSET
                || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) {
            return 55;
        }
        return -1;
    }

    /**
     * Safe outputs currently connected, best (lowest-latency wired) first.
     * Phone speakers and Bluetooth SCO-only devices are never returned.
     */
    static List<Output> availableOutputs(AudioManager am) {
        List<Output> result = new ArrayList<>();
        if (am == null) {
            return result;
        }
        AudioDeviceInfo[] devices;
        try {
            devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        } catch (Exception e) {
            return result;
        }
        if (devices == null) {
            return result;
        }
        List<AudioDeviceInfo> sorted = new ArrayList<>();
        for (AudioDeviceInfo d : devices) {
            if (d != null && isSafeOutputType(d.getType()) && score(d.getType()) >= 0) {
                sorted.add(d);
            }
        }
        Collections.sort(sorted, new Comparator<AudioDeviceInfo>() {
            @Override
            public int compare(AudioDeviceInfo a, AudioDeviceInfo b) {
                return Integer.compare(score(b.getType()), score(a.getType()));
            }
        });
        for (AudioDeviceInfo d : sorted) {
            String key = keyOf(d);
            boolean duplicate = false;
            for (Output existing : result) {
                if (existing.key.equals(key)) {
                    duplicate = true;
                    break;
                }
            }
            if (duplicate) {
                continue;
            }
            result.add(new Output(d, key, labelOf(d), kindOf(d.getType())));
        }
        return result;
    }

    /**
     * Picks the preferred output when it is connected; otherwise falls back to
     * the best available output (wired first, then Bluetooth). Null if none.
     */
    static Output chooseOutput(AudioManager am, String preferredKey) {
        List<Output> outputs = availableOutputs(am);
        if (outputs.isEmpty()) {
            return null;
        }
        if (preferredKey != null && !preferredKey.isEmpty()) {
            for (Output o : outputs) {
                if (o.key.equals(preferredKey)) {
                    return o;
                }
            }
        }
        return outputs.get(0);
    }

    /** True if the key still matches a connected safe output. */
    static boolean isOutputAvailable(AudioManager am, String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        for (Output o : availableOutputs(am)) {
            if (o.key.equals(key)) {
                return true;
            }
        }
        return false;
    }

    static AudioDeviceInfo findBuiltInMic(AudioManager am) {
        if (am == null) {
            return null;
        }
        try {
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (d != null && d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    return d;
                }
            }
        } catch (Exception ignored) { }
        return null;
    }
}
