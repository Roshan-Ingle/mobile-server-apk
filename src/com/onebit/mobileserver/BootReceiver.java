package com.onebit.mobileserver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.List;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            List<SiteConfig> sites = SiteConfig.loadAll(context);
            boolean hasAuto = false;
            for (SiteConfig s : sites) {
                if (s.autoStart) {
                    hasAuto = true;
                    break;
                }
            }
            if (hasAuto) {
                Intent svc = new Intent(context, ServerService.class);
                svc.setAction(ServerService.ACTION_START_ALL_AUTO);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(svc);
                } else {
                    context.startService(svc);
                }
            }
        }
    }
}
