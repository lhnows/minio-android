package local.minio.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public final class RestoreServiceReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if ((!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
                || !Settings.wantsServer(context)
                || !StorageLocation.selected(context).canStart()) {
            return;
        }
        try {
            context.startForegroundService(new Intent(context, MinioService.class));
        } catch (IllegalStateException | SecurityException error) {
            Log.w("MinioService", "Android did not allow restoring MinIO", error);
        }
    }
}
