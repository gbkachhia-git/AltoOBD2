/*
 * AltoOBD four-parameter live dashboard.
 * Copyright (C) 2026 AltoOBD contributors.
 * Based on AndrOBD, GPL-3.0-or-later; see LICENSE and upstream notices.
 */
package com.fr3ts0n.ecu.gui.androbd;

import android.app.AlertDialog;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.fr3ts0n.ecu.EcuDataPv;
import com.fr3ts0n.ecu.prot.obd.ObdProt;
import com.fr3ts0n.pvs.PvChangeEvent;
import com.fr3ts0n.pvs.PvChangeListener;
import com.fr3ts0n.ecu.gui.androbd.fuel.FuelMode;
import com.fr3ts0n.ecu.gui.androbd.fuel.TripFuelTracker;

import android.widget.ListAdapter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Dashboard with RPM, coolant, current petrol economy and trip-average petrol economy. */
public class DashBoardActivity extends AppCompatActivity implements PvChangeListener {
    public static final String POSITIONS = "POSITIONS";
    public static final String RES_ID = "RES_ID";
    private static ListAdapter mAdapter;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<Integer> pidNumbers = new HashSet<>();
    private final List<EcuDataPv> extraPvs = new ArrayList<>();
    private final TripFuelTracker trip = new TripFuelTracker();
    private PowerManager.WakeLock wakeLock;
    private EcuDataPv rpmPv, coolantPv, speedPv, fuelRatePv;
    private TextView rpmValue, coolantValue, currentFuelValue, tripFuelValue, status;
    private LinearLayout rpmCard, coolantCard, currentCard, tripCard;
    private Button modeButton;
    private LinearLayout extrasContainer;
    private FuelMode fuelMode = FuelMode.UNKNOWN;
    private long lastSpeedUpdateAt, lastFuelRateUpdateAt;
    private double latestSpeed = Double.NaN, latestFuelRate = Double.NaN;

    public static void setAdapter(ListAdapter adapter) { mAdapter = adapter; }

    private final Runnable sampler = new Runnable() {
        @Override public void run() {
            long now = android.os.SystemClock.elapsedRealtime();
            boolean freshSpeed = lastSpeedUpdateAt > 0 && now - lastSpeedUpdateAt <= 5000;
            boolean freshFuel = lastFuelRateUpdateAt > 0 && now - lastFuelRateUpdateAt <= 5000;
            if (fuelMode == FuelMode.PETROL && freshSpeed && freshFuel
                    && Double.isFinite(latestSpeed) && Double.isFinite(latestFuelRate)) {
                trip.update(now, Math.max(0, latestSpeed), Math.max(0, latestFuelRate));
            }
            updateFuelDisplays();
            handler.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        SettingsActivity.applyLocale(this);
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, getString(R.string.app_name));
            wakeLock.acquire(10 * 60 * 1000L);
        }
        trip.start();
        buildDashboard();
        bindPid(0x0C); // RPM
        bindPid(0x05); // coolant temperature
        bindPid(0x0D); // speed, used for km/L calculation
        bindPid(0x5E); // optional ECU fuel-rate PID, L/h
        MainActivity.setFixedPids(pidNumbers);
        updateAll();
    }

    private void buildDashboard() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(14), dp(14), dp(14));
        root.setBackgroundColor(Color.rgb(7, 18, 38));
        scroll.addView(root);

        TextView heading = new TextView(this);
        heading.setText("ALTOOBD  •  LIVE DASHBOARD");
        heading.setTextColor(Color.WHITE); heading.setTextSize(19); heading.setTypeface(null, Typeface.BOLD);
        heading.setGravity(Gravity.CENTER); heading.setPadding(0, dp(8), 0, dp(14));
        root.addView(heading);

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(2);
        rpmCard = addCard(grid, "ENGINE RPM", "----", "rpm");
        coolantCard = addCard(grid, "COOLANT TEMPERATURE", "--", "°C");
        currentCard = addCard(grid, "CURRENT PETROL CONSUMPTION", "--", "km/L");
        tripCard = addCard(grid, "TRIP-AVERAGE PETROL", "--", "km/L");
        rpmValue = (TextView) rpmCard.getTag();
        coolantValue = (TextView) coolantCard.getTag();
        currentFuelValue = (TextView) currentCard.getTag();
        tripFuelValue = (TextView) tripCard.getTag();
        root.addView(grid);
        extrasContainer = new LinearLayout(this);
        extrasContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(extrasContainer);

        modeButton = new Button(this);
        modeButton.setText("Fuel mode: UNKNOWN  •  Tap to change");
        modeButton.setOnClickListener(v -> chooseFuelMode());
        root.addView(modeButton);

        Button add = new Button(this);
        add.setText("+ Add Gauge");
        add.setOnClickListener(v -> showAddGaugeDialog());
        root.addView(add);

        status = new TextView(this);
        status.setTextColor(Color.LTGRAY); status.setTextSize(12);
        status.setPadding(dp(4), dp(12), dp(4), dp(8));
        status.setText("Connect your ELM327 adapter. ECU-supported readings will appear automatically.");
        root.addView(status);
        setContentView(scroll);
    }

    private LinearLayout addCard(GridLayout grid, String title, String initial, String unit) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(8), dp(20), dp(8), dp(20));
        card.setBackgroundColor(Color.rgb(17, 43, 76));
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = 0; lp.height = dp(150); lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        lp.setMargins(dp(5), dp(5), dp(5), dp(5));
        grid.addView(card, lp);
        TextView label = new TextView(this); label.setText(title); label.setTextColor(Color.LTGRAY);
        label.setTextSize(11); label.setGravity(Gravity.CENTER); label.setTypeface(null, Typeface.BOLD);
        card.addView(label);
        TextView value = new TextView(this); value.setText(initial); value.setTextColor(Color.rgb(65, 190, 255));
        value.setTextSize(30); value.setGravity(Gravity.CENTER); value.setTypeface(null, Typeface.BOLD);
        card.addView(value);
        TextView units = new TextView(this); units.setText(unit); units.setTextColor(Color.WHITE);
        units.setTextSize(13); units.setGravity(Gravity.CENTER); card.addView(units);
        card.setTag(value);
        return card;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void bindPid(int pid) {
        EcuDataPv pv = findPv(pid);
        if (pv != null) {
            pv.addPvChangeListener(this, PvChangeEvent.PV_MODIFIED);
            pidNumbers.add(pid);
        }
        if (pid == 0x0C) rpmPv = pv;
        if (pid == 0x05) coolantPv = pv;
        if (pid == 0x0D) speedPv = pv;
        if (pid == 0x5E) fuelRatePv = pv;
    }

    private EcuDataPv findPv(int pid) {
        if (mAdapter == null) return null;
        for (int i = 0; i < mAdapter.getCount(); i++) {
            Object item = mAdapter.getItem(i);
            if (item instanceof EcuDataPv) {
                EcuDataPv pv = (EcuDataPv) item;
                Object value = pv.get(EcuDataPv.FID_PID);
                if (value instanceof Number && ((Number) value).intValue() == pid) return pv;
            }
        }
        return null;
    }

    private double valueOf(EcuDataPv pv) {
        if (pv == null) return Double.NaN;
        Object value = pv.get(EcuDataPv.FID_VALUE);
        return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN;
    }

    private void updateAll() {
        setValue(rpmValue, rpmPv, "%.0f", "rpm");
        setValue(coolantValue, coolantPv, "%.0f", "°C");
        latestSpeed = valueOf(speedPv);
        latestFuelRate = valueOf(fuelRatePv);
        updateFuelDisplays();
        StringBuilder s = new StringBuilder();
        s.append("RPM: ").append(rpmPv == null ? "not currently available" : "waiting for ECU").append("  |  ");
        s.append("Coolant: ").append(coolantPv == null ? "not currently available" : "waiting for ECU").append("\n");
        s.append("Petrol consumption requires supported PID 01 5E (fuel rate) and a reliable petrol-mode selection.");
        status.setText(s.toString());
    }

    private void setValue(TextView view, EcuDataPv pv, String fmt, String unit) {
        double value = valueOf(pv);
        view.setText(Double.isFinite(value) ? String.format(Locale.getDefault(), fmt, value) : "N/A");
    }

    private void updateFuelDisplays() {
        if (currentFuelValue == null || tripFuelValue == null) return;
        if (fuelMode != FuelMode.PETROL) {
            currentFuelValue.setText("Select PETROL");
            tripFuelValue.setText("--");
            return;
        }
        if (fuelRatePv == null || speedPv == null) {
            currentFuelValue.setText("Not supported");
            tripFuelValue.setText("Not supported");
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (lastSpeedUpdateAt == 0 || lastFuelRateUpdateAt == 0
                || now - lastSpeedUpdateAt > 5000 || now - lastFuelRateUpdateAt > 5000) {
            currentFuelValue.setText("No live data");
            double savedAverage = trip.getPetrolTripAverageKmPerLitre();
            tripFuelValue.setText(Double.isFinite(savedAverage) ? String.format(Locale.getDefault(), "%.1f km/L", savedAverage) : "Collecting data");
            return;
        }
        if (Double.isFinite(latestSpeed) && latestSpeed < 1.0) {
            currentFuelValue.setText(String.format(Locale.getDefault(), "%.2f L/h", latestFuelRate));
        } else if (Double.isFinite(latestSpeed) && latestFuelRate > 0) {
            currentFuelValue.setText(String.format(Locale.getDefault(), "%.1f km/L", latestSpeed / latestFuelRate));
        } else {
            currentFuelValue.setText("Waiting…");
        }
        double avg = trip.getPetrolTripAverageKmPerLitre();
        tripFuelValue.setText(Double.isFinite(avg) ? String.format(Locale.getDefault(), "%.1f km/L", avg) : "Collecting data");
    }

    private void chooseFuelMode() {
        String[] modes = {"Petrol", "CNG", "Unknown"};
        new AlertDialog.Builder(this).setTitle("Select actual fuel mode")
            .setSingleChoiceItems(modes, fuelMode == FuelMode.PETROL ? 0 : fuelMode == FuelMode.CNG ? 1 : 2,
                (dialog, which) -> {
                    fuelMode = which == 0 ? FuelMode.PETROL : which == 1 ? FuelMode.CNG : FuelMode.UNKNOWN;
                    trip.setFuelMode(fuelMode);
                    modeButton.setText("Fuel mode: " + modes[which].toUpperCase(Locale.ROOT) + "  •  Tap to change");
                    dialog.dismiss(); updateFuelDisplays();
                }).setNegativeButton("Cancel", null).show();
    }

    private void showAddGaugeDialog() {
        if (mAdapter == null) { Toast.makeText(this, "OBD data list is not ready", Toast.LENGTH_SHORT).show(); return; }
        List<EcuDataPv> candidates = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < mAdapter.getCount(); i++) {
            Object item = mAdapter.getItem(i);
            if (item instanceof EcuDataPv) {
                EcuDataPv pv = (EcuDataPv) item;
                Object pidValue = pv.get(EcuDataPv.FID_PID);
                if (pidValue instanceof Number && !pidNumbers.contains(((Number) pidValue).intValue())) {
                    candidates.add(pv);
                    labels.add(String.valueOf(pv.get(EcuDataPv.FID_DESCRIPT)) + " (" + pv.getUnits() + ")");
                }
            }
        }
        if (labels.isEmpty()) { Toast.makeText(this, "No additional supported parameters found", Toast.LENGTH_SHORT).show(); return; }
        new AlertDialog.Builder(this).setTitle("Add supported OBD parameter")
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                EcuDataPv pv = candidates.get(which);
                pv.addPvChangeListener(this, PvChangeEvent.PV_MODIFIED);
                int pid = ((Number) pv.get(EcuDataPv.FID_PID)).intValue(); pidNumbers.add(pid);
                TextView added = new TextView(this);
                added.setTextColor(Color.WHITE); added.setTextSize(16); added.setPadding(dp(8), dp(10), dp(8), dp(10));
                added.setText(String.valueOf(pv.get(EcuDataPv.FID_DESCRIPT)) + ": " + pv.get(EcuDataPv.FID_VALUE) + " " + pv.getUnits());
                extrasContainer.addView(added);
                extraPvs.add(pv);
                extraViews.add(added);
                MainActivity.setFixedPids(pidNumbers);
            }).show();
    }

    @Override public void pvChanged(PvChangeEvent event) {
        handler.post(() -> {
            long now = android.os.SystemClock.elapsedRealtime();
            if (event.getSource() == speedPv) { latestSpeed = valueOf(speedPv); lastSpeedUpdateAt = now; }
            if (event.getSource() == fuelRatePv) { latestFuelRate = valueOf(fuelRatePv); lastFuelRateUpdateAt = now; }
            if (event.getSource() == rpmPv) setValue(rpmValue, rpmPv, "%.0f", "rpm");
            if (event.getSource() == coolantPv) setValue(coolantValue, coolantPv, "%.0f", "°C");
            updateFuelDisplays();
            for (int i = 0; i < extraPvs.size(); i++) {
                EcuDataPv pv = extraPvs.get(i);
                extraViews.get(i).setText(String.valueOf(pv.get(EcuDataPv.FID_DESCRIPT)) + ": " + pv.get(EcuDataPv.FID_VALUE) + " " + pv.getUnits());
            }
        });
    }
    private final List<TextView> extraViews = new ArrayList<>();

    @Override protected void onResume() { super.onResume(); MainActivity.setFixedPids(pidNumbers); handler.removeCallbacks(sampler); handler.post(sampler); }
    @Override protected void onPause() { handler.removeCallbacks(sampler); super.onPause(); }
    @Override protected void onDestroy() {
        handler.removeCallbacks(sampler);
        for (EcuDataPv pv : new EcuDataPv[]{rpmPv, coolantPv, speedPv, fuelRatePv}) if (pv != null) pv.removePvChangeListener(this);
        for (EcuDataPv pv : extraPvs) pv.removePvChangeListener(this);
        ObdProt.resetFixedPid();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        trip.stop(); super.onDestroy();
    }
    @Override public void onConfigurationChanged(Configuration config) { super.onConfigurationChanged(config); }
}
