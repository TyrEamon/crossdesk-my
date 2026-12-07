package cn.crossdesk.mobile;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/**
 * The phone's own default access network, for the performance readout. This is the transport the
 * system routes traffic over; it is not proof of which link the RTC media actually uses, so the
 * readout only names the access type and never claims the stream runs over it.
 */
final class MobileNetworkState {
    private final ConnectivityManager manager;
    private boolean registered;
    private volatile String label = "";
    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
            label = describe(capabilities);
        }
        @Override public void onLost(Network network) { label = ""; }
    };

    MobileNetworkState(Context context) {
        manager = (ConnectivityManager) context.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        refresh();
        register();
    }

    /** Wi-Fi, mobile, Ethernet or VPN; empty when nothing usable is connected. */
    String label() { return label; }

    void stop() {
        if (!registered || manager == null) return;
        registered = false;
        try { manager.unregisterNetworkCallback(callback); } catch (RuntimeException ignored) { }
    }

    private void refresh() {
        if (manager == null) return;
        try {
            Network active = manager.getActiveNetwork();
            NetworkCapabilities capabilities = active == null ? null : manager.getNetworkCapabilities(active);
            label = capabilities == null ? "" : describe(capabilities);
        } catch (RuntimeException ignored) {
            label = "";
        }
    }

    private void register() {
        if (manager == null) return;
        try {
            manager.registerDefaultNetworkCallback(callback);
            registered = true;
        } catch (RuntimeException ignored) {
            // Without a callback the one-shot read above still describes the current network.
        }
    }

    private static String describe(NetworkCapabilities capabilities) {
        if (capabilities == null) return "";
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "VPN";
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return L10n.tr("移动网络");
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return L10n.tr("以太网");
        return "";
    }
}