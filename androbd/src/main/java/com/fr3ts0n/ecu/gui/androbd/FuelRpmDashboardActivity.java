package com.fr3ts0n.ecu.gui.androbd;

import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.fr3ts0n.ecu.EcuDataItem;
import com.fr3ts0n.ecu.EcuDataPv;
import com.fr3ts0n.ecu.prot.obd.ObdProt;
import com.github.anastr.speedviewlib.AwesomeSpeedometer;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;

import java.util.Locale;

/**
 * Live driving dashboard displaying Engine RPM and selectable Petrol (km/L)
 * or CNG (km/kg, estimated) fuel consumption for the Maruti Alto 800 (796cc F8D).
 */
public class FuelRpmDashboardActivity extends AppCompatActivity {

    public enum SelectedFuel { PETROL, CNG }

    private static final String PREFS_NAME = "fuel_rpm_dash_prefs";
    private static final String KEY_SELECTED_FUEL = "selected_fuel_mode";

    // Alto 800 (2015, 796 cc, 3-cylinder F8D) fuel calculation constants
    private static final double ENGINE_DISPLACEMENT_L = 0.796;
    private static final double VOLUMETRIC_EFFICIENCY_PCT = 82.0;
    private static final double M_AIR = 28.97;             // g/mol
    private static final double R_GAS = 8.314;             // J/(mol*K)
    private static final double AFR_PETROL = 14.7;         // stoichiometric petrol AFR
    private static final double PETROL_DENSITY_GL = 745.0; // g/L
    private static final double AFR_CNG = 17.2;            // stoichiometric CNG AFR

    private static final float MAX_RPM = 7000f;
    private static final float MAX_PETROL_KML = 35f;
    private static final float MAX_CNG_KMKG = 45f;
    private static final long POLL_MS = 500L;
    private static final long MAX_GAP_MS = 10_000L;

    private static final int COLOR_PETROL = Color.parseColor("#00E5FF");
    private static final int COLOR_PETROL_BTN = Color.parseColor("#0277BD");
    private static final int COLOR_CNG = Color.parseColor("#00E676");
    private static final int COLOR_CNG_BTN = Color.parseColor("#00796B");
    private static final int COLOR_INACTIVE_BTN = Color.parseColor("#1B222C");

    private SharedPreferences prefs;
    private SelectedFuel selectedFuel = SelectedFuel.PETROL;

    private MaterialButtonToggleGroup toggleFuelMode;
    private MaterialButton btnModePetrol;
    private MaterialButton btnModeCng;
    private AwesomeSpeedometer gaugeRpm;
    private AwesomeSpeedometer gaugeFuel;
    private TextView tvFuelGaugeTitle;
    private TextView tvLiveStatus;
    private TextView tvTripSummary;
    private TextView tvTripCombined;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private long lastSampleMs = 0L;

    // Separate trip accumulators so Petrol (L) and CNG (kg) never mix
    private double petrolDistanceKm = 0.0;
    private double petrolUsedLitres = 0.0;
    private double cngDistanceKm = 0.0;
    private double cngUsedKg = 0.0;
    private double lastSpeedKmh = 0.0;
    private double lastFuelRatePerHour = 0.0;

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            updateDashboard();
            uiHandler.postDelayed(this, POLL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_fuel_rpm_dashboard);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        selectedFuel = loadSavedFuelMode();

        toggleFuelMode = findViewById(R.id.toggle_fuel_mode);
        btnModePetrol = findViewById(R.id.btn_mode_petrol);
        btnModeCng = findViewById(R.id.btn_mode_cng);
        gaugeRpm = findViewById(R.id.gauge_rpm);
        gaugeFuel = findViewById(R.id.gauge_fuel);
        tvFuelGaugeTitle = findViewById(R.id.tv_fuel_gauge_title);
        tvLiveStatus = findViewById(R.id.tv_live_status);
        tvTripSummary = findViewById(R.id.tv_trip_summary);
        tvTripCombined = findViewById(R.id.tv_trip_combined);
        Button btnReset = findViewById(R.id.btn_reset_trip);

        // Configure Engine RPM gauge
        gaugeRpm.setMinSpeed(0f);
        gaugeRpm.setMaxSpeed(MAX_RPM);
        gaugeRpm.setUnit(getString(R.string.dash_unit_rpm));
        gaugeRpm.setSpeedTextListener(v -> String.format(Locale.US, "%.0f", v));

        // Configure Fuel Consumption gauge text format
        gaugeFuel.setMinSpeed(0f);
        gaugeFuel.setSpeedTextListener(v -> String.format(Locale.US, "%.1f", v));

        // Sync initial button selection and visual styling
        toggleFuelMode.check(selectedFuel == SelectedFuel.CNG ? R.id.btn_mode_cng : R.id.btn_mode_petrol);
        applyFuelModeUi();

        toggleFuelMode.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            SelectedFuel next = (checkedId == R.id.btn_mode_cng) ? SelectedFuel.CNG : SelectedFuel.PETROL;
            if (next != selectedFuel) {
                selectedFuel = next;
                prefs.edit().putString(KEY_SELECTED_FUEL, selectedFuel.name()).apply();
                applyFuelModeUi();
                updateDashboard();
            }
        });

        btnReset.setOnClickListener(v -> {
            petrolDistanceKm = 0.0;
            petrolUsedLitres = 0.0;
            cngDistanceKm = 0.0;
            cngUsedKg = 0.0;
            lastSampleMs = 0L;
            updateSummaryViews(lastSpeedKmh, lastFuelRatePerHour);
        });

        updateSummaryViews(0.0, 0.0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (CommService.elm != null && CommService.elm.getService() == ObdProt.OBD_SVC_NONE) {
            CommService.elm.setService(ObdProt.OBD_SVC_DATA);
        }
        lastSampleMs = 0L;
        uiHandler.post(refreshTask);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(refreshTask);
    }

    private SelectedFuel loadSavedFuelMode() {
        String raw = prefs.getString(KEY_SELECTED_FUEL, SelectedFuel.PETROL.name());
        try {
            return SelectedFuel.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return SelectedFuel.PETROL;
        }
    }

    private void applyFuelModeUi() {
        boolean isCng = (selectedFuel == SelectedFuel.CNG);
        int accent = isCng ? COLOR_CNG : COLOR_PETROL;

        btnModePetrol.setBackgroundTintList(ColorStateList.valueOf(isCng ? COLOR_INACTIVE_BTN : COLOR_PETROL_BTN));
        btnModeCng.setBackgroundTintList(ColorStateList.valueOf(isCng ? COLOR_CNG_BTN : COLOR_INACTIVE_BTN));

        tvFuelGaugeTitle.setText(isCng ? R.string.dash_fuel_title_cng : R.string.dash_fuel_title_petrol);
        tvFuelGaugeTitle.setTextColor(accent);

        gaugeFuel.setMaxSpeed(isCng ? MAX_CNG_KMKG : MAX_PETROL_KML);
        gaugeFuel.setUnit(getString(isCng ? R.string.dash_unit_kmkg : R.string.dash_unit_kml));
        gaugeFuel.setSpeedometerColor(accent);
        gaugeFuel.setTrianglesColor(accent);
        gaugeFuel.setUnitTextColor(accent);
        gaugeFuel.speedTo(0f);

        updateSummaryViews(lastSpeedKmh, lastFuelRatePerHour);
    }

    private void updateDashboard() {
        double rpm = 0.0;
        double speedKmh = 0.0;
        double mapKpa = 0.0;
        double iatC = 25.0;
        double mafGs = 0.0;
        double directFuelRateLh = 0.0;
        double stftPct = 0.0;
        double ltftPct = 0.0;
        boolean imperial = (EcuDataItem.cnvSystem == EcuDataItem.SYSTEM_IMPERIAL);

        for (Object obj : ObdProt.PidPvs.values()) {
            if (!(obj instanceof EcuDataPv)) continue;
            EcuDataPv pv = (EcuDataPv) obj;
            Object pidObj = pv.get(EcuDataPv.FID_PID);
            Object valObj = pv.get(EcuDataPv.FID_VALUE);
            if (!(pidObj instanceof Number) || !(valObj instanceof Number)) continue;

            int pid = ((Number) pidObj).intValue();
            double val = ((Number) valObj).doubleValue();

            switch (pid) {
                case 0x06: // Short Term Fuel Trim Bank 1 (%)
                    stftPct = val;
                    break;
                case 0x07: // Long Term Fuel Trim Bank 1 (%)
                    ltftPct = val;
                    break;
                case 0x0B: // Intake Manifold Absolute Pressure
                    mapKpa = imperial ? (val * 3.38639) : val;
                    break;
                case 0x0C: // Engine RPM
                    rpm = val;
                    break;
                case 0x0D: // Vehicle Speed
                    speedKmh = imperial ? (val * 1.60934) : val;
                    break;
                case 0x0F: // Intake Air Temperature
                    iatC = imperial ? ((val - 32.0) * 5.0 / 9.0) : val;
                    break;
                case 0x10: // Mass Air Flow
                    mafGs = imperial ? (val * 7.55987) : val;
                    break;
                case 0x5E: // Engine Fuel Rate (L/h)
                    directFuelRateLh = val;
                    break;
                default:
                    break;
            }
        }

        double effectiveMafGs = resolveEffectiveMaf(mafGs, rpm, mapKpa, iatC, stftPct, ltftPct);
        double fuelRatePerHour = computeFuelRatePerHour(selectedFuel, directFuelRateLh, effectiveMafGs);
        float maxScale = (selectedFuel == SelectedFuel.CNG) ? MAX_CNG_KMKG : MAX_PETROL_KML;
        double instantEconomy = (speedKmh >= 2.0 && fuelRatePerHour > 0.01)
                ? Math.min(maxScale, speedKmh / fuelRatePerHour)
                : 0.0;

        long nowMs = System.currentTimeMillis();
        if (lastSampleMs > 0L) {
            long dtMs = nowMs - lastSampleMs;
            if (dtMs > 0L && dtMs <= MAX_GAP_MS) {
                double dtHours = dtMs / 3_600_000.0;
                double deltaKm = Math.max(0.0, speedKmh) * dtHours;
                double deltaFuel = Math.max(0.0, fuelRatePerHour) * dtHours;
                if (selectedFuel == SelectedFuel.CNG) {
                    cngDistanceKm += deltaKm;
                    cngUsedKg += deltaFuel;
                } else {
                    petrolDistanceKm += deltaKm;
                    petrolUsedLitres += deltaFuel;
                }
            }
        }
        lastSampleMs = nowMs;
        lastSpeedKmh = speedKmh;
        lastFuelRatePerHour = fuelRatePerHour;

        float clampedRpm = (float) Math.max(0.0, Math.min(MAX_RPM, rpm));
        float clampedEconomy = (float) Math.max(0.0, Math.min(maxScale, instantEconomy));

        gaugeRpm.speedTo(clampedRpm);
        gaugeFuel.speedTo(clampedEconomy);
        updateSummaryViews(speedKmh, fuelRatePerHour);
    }

    private double resolveEffectiveMaf(double directMafGs, double rpm, double mapKpa,
                                       double iatC, double stftPct, double ltftPct) {
        double baseMaf = directMafGs;
        if (baseMaf <= 0.05 && rpm > 100.0 && mapKpa > 5.0) {
            double iatK = (iatC > -35.0 && iatC < 120.0) ? (iatC + 273.15) : 298.15;
            double imap = (rpm * mapKpa) / iatK;
            baseMaf = (imap / 120.0) * (VOLUMETRIC_EFFICIENCY_PCT / 100.0)
                    * ENGINE_DISPLACEMENT_L * (M_AIR / R_GAS);
        }
        if (baseMaf <= 0.0) {
            return 0.0;
        }
        double trimMultiplier = 1.0 + Math.max(-0.25, Math.min(0.25, (stftPct + ltftPct) / 100.0));
        return baseMaf * trimMultiplier;
    }

    /** Returns L/h for PETROL or kg/h (estimated) for CNG. */
    private double computeFuelRatePerHour(SelectedFuel mode, double directFuelRateLh, double effectiveMafGs) {
        if (mode == SelectedFuel.PETROL && directFuelRateLh > 0.01) {
            return directFuelRateLh;
        }
        if (effectiveMafGs <= 0.0) {
            return 0.0;
        }
        if (mode == SelectedFuel.PETROL) {
            return (effectiveMafGs * 3600.0) / (AFR_PETROL * PETROL_DENSITY_GL);
        } else {
            return (effectiveMafGs * 3.6) / AFR_CNG;
        }
    }

    private void updateSummaryViews(double speedKmh, double fuelRatePerHour) {
        if (selectedFuel == SelectedFuel.CNG) {
            double avgKmKg = (cngUsedKg > 0.005) ? (cngDistanceKm / cngUsedKg) : 0.0;
            tvLiveStatus.setText(String.format(Locale.US,
                    getString(R.string.dash_status_cng_fmt), speedKmh, fuelRatePerHour));
            tvTripSummary.setText(String.format(Locale.US,
                    getString(R.string.dash_trip_cng_fmt), avgKmKg, cngDistanceKm, cngUsedKg));
        } else {
            double avgKmL = (petrolUsedLitres > 0.005) ? (petrolDistanceKm / petrolUsedLitres) : 0.0;
            tvLiveStatus.setText(String.format(Locale.US,
                    getString(R.string.dash_status_petrol_fmt), speedKmh, fuelRatePerHour));
            tvTripSummary.setText(String.format(Locale.US,
                    getString(R.string.dash_trip_petrol_fmt), avgKmL, petrolDistanceKm, petrolUsedLitres));
        }

        double totalDist = petrolDistanceKm + cngDistanceKm;
        tvTripCombined.setText(String.format(Locale.US,
                getString(R.string.dash_trip_combined_fmt), totalDist, petrolDistanceKm, cngDistanceKm));
    }
}