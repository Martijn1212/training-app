package nl.martijn.hrbroadcast;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Reads the watch's heart-rate sensor and offers it over Bluetooth LE exactly like a chest strap:
 * the standard Heart Rate service (0x180D) with the Heart Rate Measurement characteristic (0x2A37).
 * The training web app (Web Bluetooth) and most fitness apps connect to it without pairing.
 */
@SuppressLint("MissingPermission") // MainActivity asks for every permission before starting this service
public class HrService extends Service implements SensorEventListener {
    static final UUID HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    static final UUID HR_MEASUREMENT = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    static final UUID BODY_LOCATION = UUID.fromString("00002a38-0000-1000-8000-00805f9b34fb");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    /** State shown by MainActivity. */
    static volatile boolean running = false;
    static volatile int bpm = 0;
    static volatile int clients = 0;
    static volatile String status = "Stopped";
    static volatile Runnable onChange;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<BluetoothDevice> connected = new CopyOnWriteArraySet<>();
    private final Set<BluetoothDevice> subscribed = new CopyOnWriteArraySet<>();
    private SensorManager sensors;
    private BluetoothManager btm;
    private BluetoothGattServer gatt;
    private BluetoothGattCharacteristic measurement;
    private BluetoothLeAdvertiser advertiser;
    private PowerManager.WakeLock wake;
    private boolean withName = true;

    // send every second even when the value doesn't change, so the app never thinks the signal dropped
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (bpm > 0) sendBpm(bpm);
            main.postDelayed(this, 1000);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_STICKY;
        running = true;
        goForeground();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hrbroadcast:sensor");
        wake.acquire(4 * 60 * 60 * 1000L); // a long workout at most; released on stop

        sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
        // the wake-up variant keeps reporting with the screen off; plain sensors stop when the screen turns off
        Sensor hr = sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE, true);
        if (hr == null) hr = sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE);
        if (hr == null) { set("This watch has no heart-rate sensor"); stopSelf(); return START_NOT_STICKY; }
        sensors.registerListener(this, hr, SensorManager.SENSOR_DELAY_FASTEST);

        btm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = btm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) { set("Turn on Bluetooth on the watch"); return START_STICKY; }
        startGatt();
        startAdvertising(adapter);
        main.postDelayed(tick, 1000);
        return START_STICKY;
    }

    private void goForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("hr", "Heart-rate broadcast", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "hr")
                .setContentTitle("Sending heart rate")
                .setContentText("Open to stop")
                .setSmallIcon(R.drawable.ic_heart)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH | ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        }
    }

    private void startGatt() {
        gatt = btm.openGattServer(this, gattCallback);
        if (gatt == null) { set("Bluetooth server failed. Restart Bluetooth."); return; }
        BluetoothGattService svc = new BluetoothGattService(HR_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        measurement = new BluetoothGattCharacteristic(HR_MEASUREMENT, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0);
        BluetoothGattDescriptor cccd = new BluetoothGattDescriptor(CCCD,
                BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE);
        measurement.addDescriptor(cccd);
        svc.addCharacteristic(measurement);
        BluetoothGattCharacteristic loc = new BluetoothGattCharacteristic(BODY_LOCATION,
                BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ);
        svc.addCharacteristic(loc);
        gatt.addService(svc);
    }

    private void startAdvertising(BluetoothAdapter adapter) {
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) { set("This watch can't advertise over Bluetooth LE"); return; }
        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .setTimeout(0)
                .build();
        AdvertiseData data = new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceUuid(new ParcelUuid(HR_SERVICE))
                .build();
        AdvertiseData scan = new AdvertiseData.Builder().setIncludeDeviceName(withName).build();
        advertiser.startAdvertising(settings, data, scan, advCallback);
    }

    private final AdvertiseCallback advCallback = new AdvertiseCallback() {
        @Override public void onStartSuccess(AdvertiseSettings s) { set("Ready: tap Connect HR in the app. The screen may go off."); }
        @Override public void onStartFailure(int code) {
            if (code == ADVERTISE_FAILED_DATA_TOO_LARGE && withName) { // long watch name: advertise without it
                withName = false;
                startAdvertising(btm.getAdapter());
                return;
            }
            if (code == ADVERTISE_FAILED_ALREADY_STARTED) return;
            set("Bluetooth advertising failed (" + code + "). Stop, then Start again.");
        }
    };

    private final BluetoothGattServerCallback gattCallback = new BluetoothGattServerCallback() {
        @Override public void onConnectionStateChange(BluetoothDevice d, int st, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) connected.add(d);
            else { connected.remove(d); subscribed.remove(d); }
            clients = connected.size();
            set(clients > 0 ? "Connected to " + clients + (clients == 1 ? " device" : " devices") : "Ready: tap Connect HR in the app");
        }
        @Override public void onCharacteristicReadRequest(BluetoothDevice d, int id, int offset, BluetoothGattCharacteristic c) {
            byte[] v = BODY_LOCATION.equals(c.getUuid()) ? new byte[]{2} /* wrist */ : new byte[]{0, (byte) Math.min(bpm, 255)};
            gatt.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, v);
        }
        @Override public void onDescriptorReadRequest(BluetoothDevice d, int id, int offset, BluetoothGattDescriptor desc) {
            byte[] v = subscribed.contains(d) ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
            gatt.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, v);
        }
        @Override public void onDescriptorWriteRequest(BluetoothDevice d, int id, BluetoothGattDescriptor desc, boolean prepared, boolean needResponse, int offset, byte[] value) {
            if (CCCD.equals(desc.getUuid())) {
                if (value != null && value.length > 0 && (value[0] & 1) == 1) subscribed.add(d); else subscribed.remove(d);
            }
            if (needResponse) gatt.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, 0, null);
        }
    };

    @Override public void onSensorChanged(SensorEvent e) {
        int v = Math.round(e.values[0]);
        if (v <= 0 || v > 240) return; // 0 while the sensor is still finding the pulse
        boolean changed = v != bpm;
        bpm = v;
        if (changed) { sendBpm(v); ping(); }
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    @SuppressWarnings("deprecation")
    private void sendBpm(int v) {
        if (gatt == null || measurement == null || subscribed.isEmpty()) return;
        byte[] value = new byte[]{0, (byte) v}; // flags 0 = 8-bit bpm, no extras
        for (BluetoothDevice d : subscribed) {
            try {
                if (Build.VERSION.SDK_INT >= 33) gatt.notifyCharacteristicChanged(d, measurement, false, value);
                else { measurement.setValue(value); gatt.notifyCharacteristicChanged(d, measurement, false); }
            } catch (Exception ignored) { }
        }
    }

    private void set(String s) { status = s; ping(); }
    private void ping() { Runnable r = onChange; if (r != null) main.post(r); }

    @Override public void onDestroy() {
        running = false;
        main.removeCallbacks(tick);
        if (sensors != null) sensors.unregisterListener(this);
        try { if (advertiser != null) advertiser.stopAdvertising(advCallback); } catch (Exception ignored) { }
        try { if (gatt != null) { for (BluetoothDevice d : connected) gatt.cancelConnection(d); gatt.close(); } } catch (Exception ignored) { }
        if (wake != null && wake.isHeld()) wake.release();
        bpm = 0; clients = 0; status = "Stopped";
        ping();
        super.onDestroy();
    }
}
