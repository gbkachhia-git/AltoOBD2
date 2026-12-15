package com.fr3ts0n.ecu.gui.androbd;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.Toast;

import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.fr3ts0n.ecu.EcuDataItem;
import com.fr3ts0n.ecu.EcuDataPv;
import com.fr3ts0n.ecu.prot.obd.ElmProt;
import com.fr3ts0n.ecu.prot.obd.ObdProt;
import com.fr3ts0n.pvs.PvChangeEvent;
import com.fr3ts0n.pvs.PvChangeListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fullscreen landscape 3-dial instrument cluster ("Dashboard 2")
 * wired to AndrOBD's live OBD-II stream with fast PID polling.
 */
public class Dashboard2Activity extends AppCompatActivity
        implements Dashboard2ClusterView.InteractionListener {

    private static final String PREFS = "alto_dashboard2_prefs";
    private static final String KEY_CNG_MODE = "cng_mode";
    private static final String KEY_ODO_KM = "odometer_km";
    private static final String KEY_TRIP_A_KM = "trip_a_km";
    private static final String KEY_PETROL_DIST = "petrol_dist_km";
    private static final String KEY_PETROL_USED = "petrol_used_l";
    private static final String KEY_CNG_DIST = "cng_dist_km";
    private static final String KEY_CNG_USED = "cng_used_kg";

    // Alto 800 (796 cc, 3-cyl F8D) fuel math constants
    private static final double ENGINE_DISPLACEMENT_L = 0.796;
    private static final double VOLUMETRIC_EFFICIENCY_PCT = 82.0;
    private static final double M_AIR = 28.97;
    private static final double R_GAS = 8.314;
    private static final double AFR_PETROL = 14.7;
    private static final double PETROL_DENSITY_GL = 745.0;
    private static final double AFR_CNG = 17.2;

    private static final long POLL_MS = 200L;
    private static final long MAX_GAP_MS = 10_000L;

    // Strictly sorted ascending for ObdProt.setFixedPid binarySearch
    private static final int[] DASH2_PIDS = {
        0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x42, 0x5E
    };

    private SharedPreferences prefs;
    private Dashboard2ClusterView clusterView;
    private final Dashboard2ClusterView.ClusterData state = new Dashboard2ClusterView.ClusterData();

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger rxCount = new AtomicInteger(0);
    private final List<EcuDataPv> attachedPvs = new ArrayList<>();
    private boolean fixedPidsApplied = false;

    private long lastSampleMs = 0L;
    private long lastSaveMs = 0L;
    private double petrolDistKm = 0.0;
    private double petrolUsedL = 0.0;
    private double cngDistKm = 0.0;
    private double cngUsedKg = 0.0;

    private final PvChangeListener pvListener = new PvChangeListener() {
        @Override
        public void pvChanged(PvChangeEvent event) {
            rxCount.incrementAndGet();
        }
    };

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            pollObdAndRender();
            uiHandler.postDelayed(this, POLL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);

        ActionBar ab = getSupportActionBar();
        if (ab != null) ab.hide();

        setContentView(R.layout.activity_dashboard2);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        loadPersistedCounters();

        clusterView = findViewById(R.id.dashboard2_cluster);
        clusterView.setInteractionListener(this);
        clusterView.updateData(state);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        lastSampleMs = 0L;
        fixedPidsApplied = false;
        ensureObdDataServiceRunning();
        uiHandler.removeCallbacks(refreshTask);
        uiHandler.post(refreshTask);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(refreshTask);
        persistCounters();
        detachPvListeners();
        if (fixedPidsApplied) {
            ObdProt.resetFixedPid();
            fixedPidsApplied = false;
        }
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private void loadPersistedCounters() {
        state.isCngMode = prefs.getBoolean(KEY_CNG_MODE, false);
        state.odometerKm = prefs.getFloat(KEY_ODO_KM, 0f);
        state.tripAKm = prefs.getFloat(KEY_TRIP_A_KM, 0f);
        petrolDistKm = prefs.getFloat(KEY_PETROL_DIST, 0f);
        petrolUsedL = prefs.getFloat(KEY_PETROL_USED, 0f);
        cngDistKm = prefs.getFloat(KEY_CNG_DIST, 0f);
        cngUsedKg = prefs.getFloat(KEY_CNG_USED, 0f);
    }

    private void persistCounters() {
        prefs.edit()
                .putBoolean(KEY_CNG_MODE, state.isCngMode)
                .putFloat(KEY_ODO_KM, (float) state.odometerKm)
                .putFloat(KEY_TRIP_A_KM, (float) state.tripAKm)
                .putFloat(KEY_PETROL_DIST, (float) petrolDistKm)
                .putFloat(KEY_PETROL_USED, (float) petrolUsedL)
                .putFloat(KEY_CNG_DIST, (float) cngDistKm)
                .putFloat(KEY_CNG_USED, (float) cngUsedKg)
                .apply();
    }

    private void ensureObdDataServiceRunning() {
        try {
            if (CommService.elm == null) return;
            ElmProt.STAT st = CommService.elm.getStatus();
            boolean ready = (st == ElmProt.STAT.CONNECTED
                    || st == ElmProt.STAT.ECU_DETECTED
                    || st == ElmProt.STAT.INITIALIZED
                    || st == ElmProt.STAT.NODATA);
            if (ready && CommService.elm.getService() == ObdProt.OBD_SVC_NONE) {
                CommService.elm.setService(ObdProt.OBD_SVC_DATA);
            }
        } catch (Throwable ignored) {}
    }

    private void attachFastPollIfNeeded(List<Object> snapshot) {
        if (fixedPidsApplied || snapshot.size() <= 1) return;
        detachPvListeners();
        for (Object obj : snapshot) {
            if (!(obj instanceof EcuDataPv)) continue;
            EcuDataPv pv = (EcuDataPv) obj;
            Object pidObj = pv.get(EcuDataPv.FID_PID);
            if (!(pidObj instanceof Number)) continue;
            int pid = ((Number) pidObj).intValue();
            for (int wanted : DASH2_PIDS) {
                if (pid == wanted) {
                    pv.addPvChangeListener(pvListener, PvChangeEvent.PV_MODIFIED);
                    attachedPvs.add(pv);
                    break;
                }
            }
        }
        ObdProt.resetFixedPid();
        ObdProt.setFixedPid(DASH2_PIDS);
        fixedPidsApplied = true;
    }

    private void detachPvListeners() {
        for (EcuDataPv pv : attachedPvs) {
            try {
                pv.removePvChangeListener(pvListener);
            } catch (Throwable ignored) {}
        }
        attachedPvs.clear();
    }

    private void pollObdAndRender() {
        try {
            ensureObdDataServiceRunning();

            List<Object> snapshot = new ArrayList<>();
            if (ObdProt.PidPvs != null) {
                synchronized (ObdProt.PidPvs) {
                    snapshot.addAll(ObdProt.PidPvs.values());
                }
            }
            attachFastPollIfNeeded(snapshot);

            ElmProt.STAT st = (CommService.elm != null) ? CommService.elm.getStatus() : ElmProt.STAT.UNDEFINED;
            state.elmStatus = (st != null) ? st.toString() : "OFFLINE";
            state.connected = (st == ElmProt.STAT.CONNECTED || st == ElmProt.STAT.ECU_DETECTED);
            state.rxCount = rxCount.get();
            state.dtcCount = (ObdProt.tCodes != null) ? ObdProt.tCodes.size() : 0;

            boolean imperial = (EcuDataItem.cnvSystem == EcuDataItem.SYSTEM_IMPERIAL);
            double directMaf = 0.0;
            double directFuelLh = 0.0;

            for (Object obj : snapshot) {
                if (!(obj instanceof EcuDataPv)) continue;
                EcuDataPv pv = (EcuDataPv) obj;
                Object pidObj = pv.get(EcuDataPv.FID_PID);
                Object valObj = pv.get(EcuDataPv.FID_VALUE);
                if (!(pidObj instanceof Number) || !(valObj instanceof Number)) continue;

                int pid = ((Number) pidObj).intValue();
                double val = ((Number) valObj).doubleValue();

                switch (pid) {
                    case 0x04: state.engineLoadPct = val; break;
                    case 0x05: state.coolantC = imperial ? ((val - 32.0) * 5.0 / 9.0) : val; break;
                    case 0x06: state.stftPct = val; break;
                    case 0x07: state.ltftPct = val; break;
                    case 0x0B: state.mapKpa = imperial ? (val * 3.38639) : val; break;
                    case 0x0C: state.rpm = val; break;
                    case 0x0D: state.speedKmh = imperial ? (val * 1.60934) : val; break;
                    case 0x0F: state.intakeAirC = imperial ? ((val - 32.0) * 5.0 / 9.0) : val; break;
                    case 0x10: directMaf = imperial ? (val * 7.55987) : val; break;
                    case 0x11: state.throttlePct = val; break;
                    case 0x42: state.batteryV = val; break;
                    case 0x5E: directFuelLh = val; break;
                    default: break;
                }
            }

            double effMaf = resolveEffectiveMaf(directMaf, state.rpm, state.mapKpa,
                    state.intakeAirC, state.stftPct, state.ltftPct);

            state.petrolRateLh = (directFuelLh > 0.01)
                    ? directFuelLh
                    : (effMaf > 0.0 ? (effMaf * 3600.0) / (AFR_PETROL * PETROL_DENSITY_GL) : 0.0);
            state.cngRateKgh = (effMaf > 0.0) ? ((effMaf * 3.6) / AFR_CNG) : 0.0;

            state.petrolInstKmL = (state.speedKmh >= 2.0 && state.petrolRateLh > 0.01)
                    ? Math.min(40.0, state.speedKmh / state.petrolRateLh) : 0.0;
            state.cngInstKmKg = (state.speedKmh >= 2.0 && state.cngRateKgh > 0.01)
                    ? Math.min(50.0, state.speedKmh / state.cngRateKgh) : 0.0;

            state.gear = estimateAltoGear(state.speedKmh, state.rpm);
            state.ecoScore = computeEcoScore(state.rpm, state.throttlePct, state.engineLoadPct);

            long nowMs = System.currentTimeMillis();
            if (lastSampleMs > 0L) {
                long dtMs = nowMs - lastSampleMs;
                if (dtMs > 0L && dtMs <= MAX_GAP_MS) {
                    double dtH = dtMs / 3_600_000.0;
                    double dKm = Math.max(0.0, state.speedKmh) * dtH;
                    state.tripAKm += dKm;
                    state.odometerKm += dKm;
                    state.mapScrollOffset += (float) (state.speedKmh * (dtMs / 1000.0) * 1.4);

                    if (state.isCngMode) {
                        cngDistKm += dKm;
                        cngUsedKg += Math.max(0.0, state.cngRateKgh) * dtH;
                    } else {
                        petrolDistKm += dKm;
                        petrolUsedL += Math.max(0.0, state.petrolRateLh) * dtH;
                    }
                }
            }
            lastSampleMs = nowMs;

            state.petrolAvgKmL = petrolUsedL > 0.005 ? (petrolDistKm / petrolUsedL) : 0.0;
            state.cngAvgKmKg = cngUsedKg > 0.005 ? (cngDistKm / cngUsedKg) : 0.0;

            if (nowMs - lastSaveMs > 10_000L) {
                lastSaveMs = nowMs;
                persistCounters();
            }

            clusterView.updateData(state);
        } catch (Throwable ignored) {}
    }

    private double resolveEffectiveMaf(double directMafGs, double rpm, double mapKpa,
                                       double iatC, double stftPct, double ltftPct) {
        double base = directMafGs;
        if (base <= 0.05 && rpm > 100.0 && mapKpa > 5.0) {
            double iatK = (iatC > -35.0 && iatC < 120.0) ? (iatC + 273.15) : 298.15;
            double imap = (rpm * mapKpa) / iatK;
            base = (imap / 120.0) * (VOLUMETRIC_EFFICIENCY_PCT / 100.0)
                    * ENGINE_DISPLACEMENT_L * (M_AIR / R_GAS);
        }
        if (base <= 0.0) return 0.0;
        double trim = 1.0 + Math.max(-0.25, Math.min(0.25, (stftPct + ltftPct) / 100.0));
        return base * trim;
    }

    /** Estimates Maruti Alto 800 5-speed gear from RPM / speed ratio. */
    private String estimateAltoGear(double speedKmh, double rpm) {
        if (speedKmh < 3.0 || rpm < 900.0) return "N";
        double ratio = rpm / speedKmh;
        if (ratio > 115.0) return "1";
        if (ratio > 68.0) return "2";
        if (ratio > 47.0) return "3";
        if (ratio > 34.0) return "4";
        return "5";
    }

    private int computeEcoScore(double rpm, double throttlePct, double loadPct) {
        if (rpm < 500.0) return 100;
        double penalty = 0.0;
        if (rpm > 2800.0) penalty += (rpm - 2800.0) / 55.0;
        if (throttlePct > 45.0) penalty += (throttlePct - 45.0) * 0.6;
        if (loadPct > 70.0) penalty += (loadPct - 70.0) * 0.5;
        return (int) Math.max(10, Math.min(100, Math.round(100.0 - penalty)));
    }

    @Override
    public void onFuelModeSelected(boolean isCng) {
        state.isCngMode = isCng;
        persistCounters();
        clusterView.updateData(state);
        Toast.makeText(this, isCng ? "CNG Mode Active (EST)" : "Petrol Mode Active", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onTripPodClicked() {
        new AlertDialog.Builder(this)
                .setTitle("Reset Trip A")
                .setMessage("Reset Trip A distance and Petrol/CNG averages to zero?")
                .setPositiveButton("Reset", (d, w) -> {
                    state.tripAKm = 0.0;
                    petrolDistKm = 0.0;
                    petrolUsedL = 0.0;
                    cngDistKm = 0.0;
                    cngUsedKg = 0.0;
                    persistCounters();
                    clusterView.updateData(state);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void onOdometerClicked() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.format(Locale.US, "%d", Math.round(state.odometerKm)));
        new AlertDialog.Builder(this)
                .setTitle("Set Alto 800 Odometer (KM)")
                .setView(et)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        state.odometerKm = Double.parseDouble(et.getText().toString().trim());
                        persistCounters();
                        clusterView.updateData(state);
                    } catch (Exception e) {
                        Toast.makeText(this, "Enter valid kilometres", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void onRightDialClicked() {
        state.rightDialTelemetryMode = !state.rightDialTelemetryMode;
        clusterView.updateData(state);
    }
}