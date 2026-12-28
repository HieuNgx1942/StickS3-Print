package com.sticks3.companion;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Restarts StickS3BackgroundService after phone boot, app update, or Bluetooth turning ON.
 */
public class SystemBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        StickS3Core core = StickS3Core.get(context);

        if (Intent.ACTION_BOOT_COMPLETED.equals(action) ||
            Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            if (core.isBackgroundEnabled() && StickS3BackgroundService.hasBlePermissions(context)) {
                StickS3BackgroundService.startIfAllowed(context);
            }
        } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (state == BluetoothAdapter.STATE_ON) {
                core.onBluetoothAdapterStateChanged(true);
                if (core.isBackgroundEnabled() && StickS3BackgroundService.hasBlePermissions(context)) {
                    StickS3BackgroundService.startIfAllowed(context);
                }
            } else if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                core.onBluetoothAdapterStateChanged(false);
            }
        }
    }
}
