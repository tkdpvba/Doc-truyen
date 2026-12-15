package com.tkdpvba.doctruyen;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Giữ cho app tiếp tục đọc khi tắt màn hình hoặc chuyển sang app khác. */
public class PlayService extends Service {
    private static final int ID = 1;
    private Player player;
    private PowerManager.WakeLock lock;

    @Override
    public void onCreate() {
        super.onCreate();
        player = Player.get(this);
        getSystemService(NotificationManager.class)
                .createNotificationChannel(new NotificationChannel("doc", "Đang đọc", NotificationManager.IMPORTANCE_LOW));
        lock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "doctruyen:doc");
        lock.setReferenceCounted(false);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        show();
        player.service = this::update;
        String action = intent == null ? null : intent.getAction();
        if ("toggle".equals(action)) player.toggle();
        if ("next".equals(action)) player.skip(1);
        if ("close".equals(action)) {
            player.pause();
            close();
        } else {
            update();
        }
        return START_NOT_STICKY;
    }

    private void update() {
        if (player.playing) {
            lock.acquire(4 * 60 * 60 * 1000L);
        } else if (lock.isHeld()) {
            lock.release();
        }
        if ("Đã đọc hết.".equals(player.status)) {
            close();
            return;
        }
        getSystemService(NotificationManager.class).notify(ID, build());
    }

    private void close() {
        player.service = null;
        if (lock.isHeld()) lock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void show() {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(ID, build());
        }
    }

    private Notification build() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "doc")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Đọc Truyện")
                .setContentText(player.status)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .addAction(action(player.playing ? "Tạm dừng" : "Nghe tiếp", "toggle", 1))
                .addAction(action("Câu sau", "next", 2))
                .addAction(action("Tắt", "close", 3))
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2))
                .build();
    }

    private Notification.Action action(String title, String name, int code) {
        PendingIntent pi = PendingIntent.getForegroundService(this, code,
                new Intent(this, PlayService.class).setAction(name), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(null, title, pi).build();
    }

    @Override
    public void onDestroy() {
        if (lock.isHeld()) lock.release();
        player.service = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
