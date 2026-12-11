package local.minio.android;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.Set;

public final class MainActivity extends Activity {
    private static final int SHARED_STORAGE_ACCESS = 10;
    private final Handler refresh = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView endpoints;
    private TextView storagePath;
    private Button storage;
    private Button battery;
    private String pendingLocation;
    private Button start;
    private Button stop;
    private Button console;
    private final Runnable render = new Runnable() {
        @Override
        public void run() {
            renderState();
            refresh.postDelayed(this, 750);
        }
    };

    @Override
    public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        if (savedState != null) {
            pendingLocation = savedState.getString("pendingStorageLocation");
        }
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);

        text(content, "MinIO", 28);
        status = text(content, "", 17);
        endpoints = text(content, "", 15);
        endpoints.setTextIsSelectable(true);
        storagePath = text(content, "", 15);
        storagePath.setTextIsSelectable(true);
        storage = button(content, "存储位置", view -> chooseStorage());
        battery = button(content, "允许后台持续运行", view -> requestBatteryExemption());
        text(content, "账户  " + Settings.USER, 16);
        TextView password = text(content, "", 16);
        password.setTextIsSelectable(true);
        password.setVisibility(View.GONE);

        Button show = button(content, "显示密码", view -> {
            boolean visible = password.getVisibility() == View.VISIBLE;
            if (!visible) {
                try {
                    password.setText(Settings.password(this));
                } catch (IllegalStateException error) {
                    toast(error.getMessage());
                    return;
                }
            }
            password.setVisibility(visible ? View.GONE : View.VISIBLE);
            ((Button) view).setText(visible ? "显示密码" : "隐藏密码");
        });
        show.setAllCaps(false);

        start = button(content, "启动 MinIO", view -> {
            startForegroundService(new Intent(this, MinioService.class).setAction(MinioService.START));
            start.setEnabled(false);
            storage.setEnabled(false);
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
                    && !getPreferences(MODE_PRIVATE).getBoolean("notificationRequested", false)) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("notificationRequested", true).apply();
                requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        });
        stop = button(content, "停止 MinIO", view ->
                startService(new Intent(this, MinioService.class).setAction(MinioService.STOP)));
        console = button(content, "打开网页控制台", view -> {
            Uri uri = Uri.parse("http://127.0.0.1:" + Settings.CONSOLE_PORT);
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (ActivityNotFoundException error) {
                Toast.makeText(this, "请在浏览器打开 " + uri, Toast.LENGTH_LONG).show();
            }
        });
        renderState();
    }

    @Override
    protected void onStart() {
        super.onStart();
        refresh.post(render);
    }

    @Override
    protected void onStop() {
        refresh.removeCallbacks(render);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("pendingStorageLocation", pendingLocation);
    }

    private boolean canChangeStorage() {
        return MinioService.state == MinioService.State.STOPPED
                || MinioService.state == MinioService.State.ERROR;
    }

    private void chooseStorage() {
        List<StorageLocation> choices = StorageLocation.available(this);
        String currentId = StorageLocation.selected(this).id;
        String[] entries = new String[choices.size()];
        int selected = -1;
        for (int i = 0; i < choices.size(); i++) {
            StorageLocation location = choices.get(i);
            entries[i] = location.label + "\n" + location.displayPath;
            if (location.id.equals(currentId)) {
                selected = i;
            }
        }
        String title = StorageLocation.supportsSharedStorage()
                ? "存储位置 · 对象留在原位置"
                : "外置存储需要 Android 11 或以上";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(entries, selected, (dialog, index) -> {
                    dialog.dismiss();
                    selectLocation(choices.get(index));
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void selectLocation(StorageLocation location) {
        if (!canChangeStorage()) {
            toast("请先停止 MinIO");
            return;
        }
        if (location.isShared() && !StorageLocation.hasSharedAccess()) {
            pendingLocation = location.id;
            Uri app = Uri.fromParts("package", getPackageName(), null);
            try {
                startActivityForResult(new Intent(
                        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, app),
                        SHARED_STORAGE_ACCESS);
            } catch (ActivityNotFoundException | SecurityException error) {
                pendingLocation = null;
                toast("请在系统设置中允许 MinIO 管理所有文件后再选择");
            }
            return;
        }
        if (!location.save(this)) {
            toast("无法保存存储位置");
            return;
        }
        renderState();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SHARED_STORAGE_ACCESS || pendingLocation == null) {
            return;
        }
        String id = pendingLocation;
        pendingLocation = null;
        if (!StorageLocation.hasSharedAccess()) {
            toast("选择共享存储需要系统文件访问权限");
            return;
        }
        StorageLocation location = StorageLocation.find(this, id);
        if (location == null) {
            toast("所选磁盘已断开");
            return;
        }
        selectLocation(location);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void requestBatteryExemption() {
        Uri app = Uri.fromParts("package", getPackageName(), null);
        try {
            startActivity(new Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app));
        } catch (ActivityNotFoundException | SecurityException error) {
            toast("请在系统的应用电池设置中允许 MinIO 不受电池优化限制");
        }
    }

    private void renderState() {
        MinioService.State state = MinioService.state;
        switch (state) {
            case STARTING: status.setText(MinioService.detail.isEmpty() ? "正在启动" : MinioService.detail); break;
            case READY: status.setText("服务运行中"); break;
            case STOPPING: status.setText("正在停止"); break;
            case ERROR: status.setText("服务已退出\n" + MinioService.detail); break;
            default: status.setText("服务未启动");
        }
        StorageLocation location = StorageLocation.selected(this);
        boolean canStart = location.canStart();
        String locationText = "存储  " + location.label + "\n" + location.displayPath;
        if (!canStart) {
            locationText += "\n" + location.problem();
        }
        if (!locationText.contentEquals(storagePath.getText())) {
            storagePath.setText(locationText);
        }
        storage.setEnabled(canChangeStorage());
        boolean exempt = Settings.ignoresBatteryOptimizations(this);
        battery.setEnabled(!exempt);
        String batteryLabel = exempt ? "已允许后台持续运行" : "允许后台持续运行";
        if (!batteryLabel.contentEquals(battery.getText())) {
            battery.setText(batteryLabel);
        }
        start.setEnabled(canChangeStorage() && canStart);
        stop.setEnabled(state == MinioService.State.STARTING || state == MinioService.State.READY);
        console.setEnabled(state == MinioService.State.READY);

        Set<String> addresses = Settings.lanAddresses(this);
        String host = addresses.isEmpty() ? "127.0.0.1" : addresses.iterator().next();
        String addressText = "S3  http://" + host + ":" + Settings.API_PORT
                + "\n控制台  http://" + host + ":" + Settings.CONSOLE_PORT;
        if (!addressText.contentEquals(endpoints.getText())) {
            endpoints.setText(addressText);
        }
    }

    private TextView text(LinearLayout content, String value, int size) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setText(value);
        content.addView(view);
        return view;
    }

    private Button button(LinearLayout content, String title, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setOnClickListener(action);
        content.addView(button);
        return button;
    }
}
