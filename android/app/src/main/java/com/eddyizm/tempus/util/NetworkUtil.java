package com.eddyizm.tempus.util;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;

import com.eddyizm.tempus.App;
import com.eddyizm.tempus.homemusic.HomeServerStatus;
import com.eddyizm.tempus.homemusic.HubConfig;
import com.eddyizm.tempus.subsonic.utils.CacheUtil;

public class NetworkUtil {
    /** Whether the device currently has a usable internet connection, regardless of server reachability. */
    public static boolean hasInternet() {
        ConnectivityManager connectivityManager = (ConnectivityManager) App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivityManager != null) {
            Network network = connectivityManager.getActiveNetwork();
            if (network != null) {
                NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(network);
                if (capabilities != null) {
                    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                }
            }
        }
        return false;
    }

    public static boolean isOffline() {
        // A VPN such as Tailscale often has no VALIDATED network, so HomeMusic asks the phone and the server instead.
        if (HubConfig.isEnabled()) return !CacheUtil.isConnected() || HomeServerStatus.isEffectiveOffline();

        ConnectivityManager connectivityManager = (ConnectivityManager) App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE);

        if (connectivityManager != null) {
            Network network = connectivityManager.getActiveNetwork();

            if (network != null) {
                NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(network);

                if (capabilities != null) {
                    return !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                }
            }
        }

        return true;
    }
}
