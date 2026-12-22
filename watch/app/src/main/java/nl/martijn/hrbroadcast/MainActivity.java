package nl.martijn.hrbroadcast;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** One round screen: big heart rate, status line and a Start/Stop button. */
public class MainActivity extends Activity {
    private TextView bpmView, statusView;
    private Button button;
    private boolean askedBackground = false;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setBackgroundColor(Color.BLACK);
        col.setPadding(24, 24, 24, 24);

        bpmView = new TextView(this);
        bpmView.setTextSize(44);
        bpmView.setTypeface(Typeface.DEFAULT_BOLD);
        bpmView.setTextColor(Color.rgb(229, 72, 77));
        bpmView.setGravity(Gravity.CENTER);

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(Color.LTGRAY);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, 6, 0, 10);

        button = new Button(this);
        button.setOnClickListener(v -> { if (HrService.running) stopService(new Intent(this, HrService.class)); else startIfAllowed(); });

        col.addView(bpmView);
        col.addView(statusView);
        col.addView(button);
        setContentView(col);
    }

    @Override protected void onResume() { super.onResume(); HrService.onChange = this::render; render(); }
    @Override protected void onPause() { HrService.onChange = null; super.onPause(); }

    private String[] needed() {
        List<String> p = new ArrayList<>();
        p.add("android.permission.BODY_SENSORS");
        if (Build.VERSION.SDK_INT >= 31) { p.add("android.permission.BLUETOOTH_ADVERTISE"); p.add("android.permission.BLUETOOTH_CONNECT"); }
        if (Build.VERSION.SDK_INT >= 33) p.add("android.permission.POST_NOTIFICATIONS");
        return p.toArray(new String[0]);
    }

    private void startIfAllowed() {
        List<String> missing = new ArrayList<>();
        for (String p : needed()) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (!missing.isEmpty()) { requestPermissions(missing.toArray(new String[0]), 1); return; }
        // background sensor access has to be asked separately, after the normal one; it keeps readings coming with the screen off
        if (Build.VERSION.SDK_INT >= 33 && !askedBackground
                && checkSelfPermission("android.permission.BODY_SENSORS_BACKGROUND") != PackageManager.PERMISSION_GRANTED) {
            askedBackground = true;
            requestPermissions(new String[]{"android.permission.BODY_SENSORS_BACKGROUND"}, 2);
            return;
        }
        startForegroundService(new Intent(this, HrService.class));
        HrService.status = "Starting…";
        render();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == 2) { startIfAllowed(); return; } // background access is a bonus: start either way
        for (int i = 0; i < perms.length; i++) {
            // notifications are optional; sensors and Bluetooth are required
            if (results[i] != PackageManager.PERMISSION_GRANTED && !perms[i].endsWith("POST_NOTIFICATIONS")) {
                HrService.status = "Allow sensors and nearby devices in Settings > Apps > HR Broadcast";
                render();
                return;
            }
        }
        startIfAllowed();
    }

    private void render() {
        boolean on = HrService.running;
        bpmView.setText(on ? (HrService.bpm > 0 ? "♥ " + HrService.bpm : "♥ --") : "♥");
        statusView.setText(on && HrService.bpm == 0 && HrService.status.startsWith("Ready") ? "Finding your pulse… wear the watch snug" : HrService.status);
        // keep it short on the round screen

        button.setText(on ? "Stop" : "Start");
    }
}
