package com.medram.aurelserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import java.io.File;

/** Runs /data/local/tmp/<name>.sh inside the app: a foreground service starting a program, as Aurel Server does. */
public class Run extends Service {
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("run", "run", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, "run").setSmallIcon(android.R.drawable.stat_sys_download).build());
        getExternalFilesDirs(null);  // makes the app's own folder on an SD card
        String name = intent.getStringExtra("name");
        new Thread() { @Override public void run() {  // android.jar has no lambdas for javac
            File rc = new File(getFilesDir(), name + ".rc"), out = new File(getFilesDir(), name + ".log");
            rc.delete();
            int code = -1;
            try {
                code = new ProcessBuilder("/system/bin/sh", "/data/local/tmp/" + name + ".sh").directory(getFilesDir())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(out)).start().waitFor();
            } catch (Exception e) {
                android.util.Log.e("qbt-test", name, e);
            }
            try (java.io.FileWriter w = new java.io.FileWriter(rc)) { w.write("" + code); } catch (Exception ignored) { }
        } }.start();
        return START_NOT_STICKY;
    }
}
