package rikka.shizuku;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;

import com.sticks3.companion.ShizukuBridge;

import moe.shizuku.api.BinderContainer;

/**
 * Pure-Android ContentProvider that receives the Shizuku server IBinder.
 * Zero androidx dependencies; matches official RikkaApps/Shizuku-API wire protocol.
 */
public class ShizukuProvider extends ContentProvider {

    public static final String METHOD_SEND_BINDER = "sendBinder";
    public static final String METHOD_GET_BINDER = "getBinder";
    public static final String EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER";
    public static final String MANAGER_APPLICATION_ID = "moe.shizuku.privileged.api";

    @Override
    public void attachInfo(Context context, ProviderInfo info) {
        super.attachInfo(context, info);
        if (info.multiprocess) {
            throw new IllegalStateException("android:multiprocess must be false");
        }
        if (!info.exported) {
            throw new IllegalStateException("android:exported must be true");
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (extras == null) return null;
        extras.setClassLoader(BinderContainer.class.getClassLoader());

        Bundle reply = new Bundle();
        if (METHOD_SEND_BINDER.equals(method)) {
            if (ShizukuBridge.isBinderAlive()) {
                return reply;
            }
            BinderContainer container = extras.getParcelable(EXTRA_BINDER);
            if (container != null && container.binder != null && getContext() != null) {
                ShizukuBridge.onBinderReceived(container.binder, getContext().getPackageName());
            }
            return reply;
        } else if (METHOD_GET_BINDER.equals(method)) {
            IBinder binder = ShizukuBridge.getBinder();
            if (binder == null || !binder.pingBinder()) {
                return null;
            }
            reply.putParcelable(EXTRA_BINDER, new BinderContainer(binder));
            return reply;
        }
        return reply;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
