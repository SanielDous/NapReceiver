package io.github.sanieldous.napreceiver;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import java.io.IOException;

/**
 * A VPN app for the tests (issue #430): it takes all IPv4 traffic of the one app named in {@link
 * #FOR_APP} and lets no connection pass beside it, as most VPN apps do. Nothing reads the tunnel, so
 * what goes in reaches nobody. With {@link #EXCEPT_APP} instead it takes the traffic of every app but the
 * one named, as a VPN app in which the user excluded that app (issue #183). It runs in the process of the test APK; Java, because that process
 * has no Kotlin library. Started and stopped by root on the emulator of the pipeline.
 */
public class TunnelToNowhere extends VpnService {
    public static final String FOR_APP = "for_app";
    public static final String EXCEPT_APP = "except_app";

    private ParcelFileDescriptor tunnel;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String app = intent == null ? null : intent.getStringExtra(FOR_APP);
        String except = intent == null ? null : intent.getStringExtra(EXCEPT_APP);
        if (app == null && except == null) {
            end();
            stopSelf();
            return START_NOT_STICKY;
        }
        // Null: the test has given this package the right to be the VPN app.
        if (prepare(this) != null) throw new IllegalStateException("this package may not be a VPN app");
        try {
            Builder builder = new Builder()
                    .setSession("test")
                    .addAddress("10.99.0.2", 32)
                    .addRoute("0.0.0.0", 0);
            if (app != null) builder.addAllowedApplication(app);
            else builder.addDisallowedApplication(except);
            tunnel = builder.establish();
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        end();
        super.onDestroy();
    }

    private void end() {
        if (tunnel == null) return;
        try {
            tunnel.close();
        } catch (IOException e) {
            // Closed is closed.
        }
        tunnel = null;
    }
}
