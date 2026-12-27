package com.fr3ts0n.ecu.gui.androbd;

import com.fr3ts0n.ecu.prot.obd.ElmProt;
import com.fr3ts0n.pvs.PvChangeEvent;
import com.fr3ts0n.pvs.PvChangeListener;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import android.annotation.SuppressLint;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.fr3ts0n.ecu.EcuDataItem;
import com.fr3ts0n.ecu.EcuDataPv;
import com.fr3ts0n.ecu.prot.obd.ObdProt;
import com.github.anastr.speedviewlib.AwesomeSpeedometer;

import java.util.Locale;

/**
 * Resizable, color- and font-size-customizable driving dashboard showing
 * Engine RPM and selectable Petrol (km/L) or CNG (km/kg, EST) fuel consumption
 * for the Maruti Alto 800 (796 cc F8D).
 */
public class FuelRpmDashboardActivity extends AppCompatActivity {

    public enum SelectedFuel { PETROL, CNG }

    private static final String PREFS_NAME = "fuel_rpm_dash_prefs";
    private static final String KEY_SELECTED_FUEL = "selected_fuel_mode";

    // Style & size preference keys
    private static final String KEY_RPM_PANEL_DP = "rpm_panel_dp";
    private static final String KEY_FUEL_PANEL_DP = "fuel_panel_dp";
    private static final String KEY_TRIP_PANEL_DP = "trip_panel_dp";
    private static final String KEY_PANEL_WIDTH_PCT = "panel_width_pct";

    private static final String KEY_TITLE_SP = "title_sp";
    private static final String KEY_GAUGE_VAL_SP = "gauge_val_sp";
    private static final String KEY_GAUGE_UNIT_SP = "gauge_unit_sp";
    private static final String KEY_INFO_SP = "info_sp";
    private static final String KEY_BUTTON_SP = "button_sp";

    private static final String KEY_COLOR_BG = "color_bg";
    private static final String KEY_COLOR_PANEL = "color_panel";
    private static final String KEY_COLOR_TEXT_PRIMARY = "color_text_primary";
    private static final String KEY_COLOR_TEXT_SECONDARY = "color_text_secondary";
    private static final String KEY_COLOR_RPM = "color_rpm";
    private static final String KEY_COLOR_PETROL = "color_petrol";
    private static final String KEY_COLOR_CNG = "color_cng";
    private static final String KEY_COLOR_BUTTON = "color_button";

    // Alto 800 (2015, 796 cc, 3-cylinder F8D) fuel constants
    private static final double ENGINE_DISPLACEMENT_L = 0.796;
    private static final double VOLUMETRIC_EFFICIENCY_PCT = 82.0;
    private static final double M_AIR = 28.97;
    private static final double R_GAS = 8.314;
    private static final double AFR_PETROL = 14.7;
    private static final double PETROL_DENSITY_GL = 745.0;
    private static final double AFR_CNG = 17.2;

    private static final float MAX_RPM = 7000f;
    private static final float MAX_PETROL_KML = 35f;
    private static final float MAX_CNG_KMKG = 45f;
    private static final long POLL_MS = 500L;
    private static final long MAX_GAP_MS = 10_000L;

    // Default style values
    private static final int DEF_RPM_PANEL_DP = 245;
    private static final int DEF_FUEL_PANEL_DP = 275;
    private static final int DEF_TRIP_PANEL_DP = 155;
    private static final int DEF_PANEL_WIDTH_PCT = 100;

    private static final int DEF_TITLE_SP = 15;
    private static final int DEF_GAUGE_VAL_SP = 22;
    private static final int DEF_GAUGE_UNIT_SP = 12;
    private static final int DEF_INFO_SP = 14;
    private static final int DEF_BUTTON_SP = 14;

    private static final int DEF_COLOR_BG = Color.parseColor("#10141A");
    private static final int DEF_COLOR_PANEL = Color.parseColor("#1B222C");
    private static final int DEF_COLOR_TEXT_PRIMARY = Color.parseColor("#FFFFFF");
    private static final int DEF_COLOR_TEXT_SECONDARY = Color.parseColor("#B0BEC5");
    private static final int DEF_COLOR_RPM = Color.parseColor("#FFA726");
    private static final int DEF_COLOR_PETROL = Color.parseColor("#00E5FF");
    private static final int DEF_COLOR_CNG = Color.parseColor("#00E676");
    private static final int DEF_COLOR_BUTTON = Color.parseColor("#37474F");

    private static final String[] PRESET_COLOR_NAMES = {
        "Midnight Dark", "Charcoal Panel", "Pure Black", "Light Daylight",
        "Pure White", "Soft Silver", "Amber Orange", "Electric Cyan",
        "Emerald Green", "Racing Red", "Royal Blue", "Bright Yellow"
    };
    private static final int[] PRESET_COLORS = {
        0xFF10141A, 0xFF1B222C, 0xFF000000, 0xFFF2F4F7,
        0xFFFFFFFF, 0xFFB0BEC5, 0xFFFFA726, 0xFF00E5FF,
        0xFF00E676, 0xFFFF1744, 0xFF1565C0, 0xFFFFEA00
    };

    private SharedPreferences prefs;
	private DrivingAlertMonitor alertMonitor;
    private SelectedFuel selectedFuel = SelectedFuel.PETROL;

    // Active customizable properties
    private int rpmPanelDp = DEF_RPM_PANEL_DP;
    private int fuelPanelDp = DEF_FUEL_PANEL_DP;
    private int tripPanelDp = DEF_TRIP_PANEL_DP;
    private int panelWidthPct = DEF_PANEL_WIDTH_PCT;

    private int titleSp = DEF_TITLE_SP;
    private int gaugeValSp = DEF_GAUGE_VAL_SP;
    private int gaugeUnitSp = DEF_GAUGE_UNIT_SP;
    private int infoSp = DEF_INFO_SP;
    private int buttonSp = DEF_BUTTON_SP;

    private int colorBg = DEF_COLOR_BG;
    private int colorPanel = DEF_COLOR_PANEL;
    private int colorTextPrimary = DEF_COLOR_TEXT_PRIMARY;
    private int colorTextSecondary = DEF_COLOR_TEXT_SECONDARY;
    private int colorRpm = DEF_COLOR_RPM;
    private int colorPetrol = DEF_COLOR_PETROL;
    private int colorCng = DEF_COLOR_CNG;
    private int colorButton = DEF_COLOR_BUTTON;

    // Views
    private ScrollView scrollRoot;
    private LinearLayout contentRoot;
    private LinearLayout panelRpm;
    private LinearLayout panelFuel;
    private LinearLayout panelTrip;
    private TextView btnModePetrol;
    private TextView btnModeCng;
    private TextView btnCustomize;
    private TextView tvRpmTitle;
    private TextView tvFuelGaugeTitle;
    private TextView tvLiveStatus;
    private TextView tvTripSummary;
    private TextView tvTripCombined;
    private TextView handleRpm;
    private TextView handleFuel;
    private TextView handleTrip;
    private Button btnResetTrip;
    private AwesomeSpeedometer gaugeRpm;
    private AwesomeSpeedometer gaugeFuel;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private long lastSampleMs = 0L;

    // Separate trip accumulators for Petrol and CNG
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

        try {
            setContentView(R.layout.activity_fuel_rpm_dashboard);

            prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
			alertMonitor = new DrivingAlertMonitor(this);
            loadSavedPreferences();

            bindViews();
            setupListeners();

            // Apply saved sizes, fonts, and colors once layout is ready
            contentRoot.post(() -> {
                initGauges();
                applyAllCustomizations();
            });

            updateSummaryViews(0.0, 0.0);
        } catch (Throwable t) {
            Toast.makeText(this, "Dashboard error: " + t.getClass().getSimpleName()
                    + " - " + t.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void bindViews() {
        scrollRoot = findViewById(R.id.dash_scroll_root);
        contentRoot = findViewById(R.id.dash_content_root);
        panelRpm = findViewById(R.id.panel_rpm);
        panelFuel = findViewById(R.id.panel_fuel);
        panelTrip = findViewById(R.id.panel_trip);

        btnModePetrol = findViewById(R.id.btn_mode_petrol);
        btnModeCng = findViewById(R.id.btn_mode_cng);
        btnCustomize = findViewById(R.id.btn_customize_dash);
        tvRpmTitle = findViewById(R.id.tv_rpm_title);
        tvFuelGaugeTitle = findViewById(R.id.tv_fuel_gauge_title);
        tvLiveStatus = findViewById(R.id.tv_live_status);
        tvTripSummary = findViewById(R.id.tv_trip_summary);
        tvTripCombined = findViewById(R.id.tv_trip_combined);
        handleRpm = findViewById(R.id.handle_rpm);
        handleFuel = findViewById(R.id.handle_fuel);
        handleTrip = findViewById(R.id.handle_trip);
        btnResetTrip = findViewById(R.id.btn_reset_trip);
        gaugeRpm = findViewById(R.id.gauge_rpm);
        gaugeFuel = findViewById(R.id.gauge_fuel);
    }

    private void setupListeners() {
        btnModePetrol.setOnClickListener(v -> switchFuelMode(SelectedFuel.PETROL));
        btnModeCng.setOnClickListener(v -> switchFuelMode(SelectedFuel.CNG));
        btnCustomize.setOnClickListener(v -> showCustomizeMenu());

        btnResetTrip.setOnClickListener(v -> {
            petrolDistanceKm = 0.0;
            petrolUsedLitres = 0.0;
            cngDistanceKm = 0.0;
            cngUsedKg = 0.0;
            lastSampleMs = 0L;
            updateSummaryViews(lastSpeedKmh, lastFuelRatePerHour);
        });

        // Attach live vertical drag-to-resize handles to each panel
        attachDragResizeHandle(handleRpm, panelRpm, 140, 440, KEY_RPM_PANEL_DP, dp -> rpmPanelDp = dp);
        attachDragResizeHandle(handleFuel, panelFuel, 160, 460, KEY_FUEL_PANEL_DP, dp -> fuelPanelDp = dp);
        attachDragResizeHandle(handleTrip, panelTrip, 100, 320, KEY_TRIP_PANEL_DP, dp -> tripPanelDp = dp);
    }

    private interface IntConsumer {
        void accept(int value);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachDragResizeHandle(
            View handle, View panel, int minDp, int maxDp, String prefKey, IntConsumer onHeightChanged) {
        final float[] startRawY = {0f};
        final int[] startHeightPx = {0};

        handle.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    // Prevent ScrollView from intercepting vertical drag gestures
                    if (scrollRoot != null) scrollRoot.requestDisallowInterceptTouchEvent(true);
                    startRawY[0] = event.getRawY();
                    startHeightPx[0] = panel.getHeight();
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (scrollRoot != null) scrollRoot.requestDisallowInterceptTouchEvent(true);
                    int minPx = dpToPx(minDp);
                    int maxPx = dpToPx(maxDp);
                    int deltaPx = Math.round(event.getRawY() - startRawY[0]);
                    int newHeightPx = Math.max(minPx, Math.min(maxPx, startHeightPx[0] + deltaPx));
                    ViewGroup.LayoutParams lp = panel.getLayoutParams();
                    lp.height = newHeightPx;
                    panel.setLayoutParams(lp);
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (scrollRoot != null) scrollRoot.requestDisallowInterceptTouchEvent(false);
                    int finalDp = Math.max(minDp, Math.min(maxDp, pxToDp(panel.getLayoutParams().height)));
                    onHeightChanged.accept(finalDp);
                    prefs.edit().putInt(prefKey, finalDp).apply();
                    return true;

                default:
                    return false;
            }
        });
    }

    private void initGauges() {
        try {
            gaugeRpm.setMinSpeed(0f);
            gaugeRpm.setMaxSpeed(MAX_RPM);
            gaugeRpm.setUnit(getString(R.string.dash_unit_rpm));
            gaugeRpm.setSpeedTextListener(v -> String.format(Locale.US, "%.0f", v));

            gaugeFuel.setMinSpeed(0f);
            gaugeFuel.setSpeedTextListener(v -> String.format(Locale.US, "%.1f", v));
        } catch (Throwable ignored) {}
    }

    private void loadSavedPreferences() {
        String rawFuel = prefs.getString(KEY_SELECTED_FUEL, SelectedFuel.PETROL.name());
        try {
            selectedFuel = SelectedFuel.valueOf(rawFuel);
        } catch (IllegalArgumentException e) {
            selectedFuel = SelectedFuel.PETROL;
        }

        rpmPanelDp = prefs.getInt(KEY_RPM_PANEL_DP, DEF_RPM_PANEL_DP);
        fuelPanelDp = prefs.getInt(KEY_FUEL_PANEL_DP, DEF_FUEL_PANEL_DP);
        tripPanelDp = prefs.getInt(KEY_TRIP_PANEL_DP, DEF_TRIP_PANEL_DP);
        panelWidthPct = prefs.getInt(KEY_PANEL_WIDTH_PCT, DEF_PANEL_WIDTH_PCT);

        titleSp = prefs.getInt(KEY_TITLE_SP, DEF_TITLE_SP);
        gaugeValSp = prefs.getInt(KEY_GAUGE_VAL_SP, DEF_GAUGE_VAL_SP);
        gaugeUnitSp = prefs.getInt(KEY_GAUGE_UNIT_SP, DEF_GAUGE_UNIT_SP);
        infoSp = prefs.getInt(KEY_INFO_SP, DEF_INFO_SP);
        buttonSp = prefs.getInt(KEY_BUTTON_SP, DEF_BUTTON_SP);

        colorBg = prefs.getInt(KEY_COLOR_BG, DEF_COLOR_BG);
        colorPanel = prefs.getInt(KEY_COLOR_PANEL, DEF_COLOR_PANEL);
        colorTextPrimary = prefs.getInt(KEY_COLOR_TEXT_PRIMARY, DEF_COLOR_TEXT_PRIMARY);
        colorTextSecondary = prefs.getInt(KEY_COLOR_TEXT_SECONDARY, DEF_COLOR_TEXT_SECONDARY);
        colorRpm = prefs.getInt(KEY_COLOR_RPM, DEF_COLOR_RPM);
        colorPetrol = prefs.getInt(KEY_COLOR_PETROL, DEF_COLOR_PETROL);
        colorCng = prefs.getInt(KEY_COLOR_CNG, DEF_COLOR_CNG);
        colorButton = prefs.getInt(KEY_COLOR_BUTTON, DEF_COLOR_BUTTON);
    }

    private void saveStylePreferences() {
        prefs.edit()
                .putInt(KEY_RPM_PANEL_DP, rpmPanelDp)
                .putInt(KEY_FUEL_PANEL_DP, fuelPanelDp)
                .putInt(KEY_TRIP_PANEL_DP, tripPanelDp)
                .putInt(KEY_PANEL_WIDTH_PCT, panelWidthPct)
                .putInt(KEY_TITLE_SP, titleSp)
                .putInt(KEY_GAUGE_VAL_SP, gaugeValSp)
                .putInt(KEY_GAUGE_UNIT_SP, gaugeUnitSp)
                .putInt(KEY_INFO_SP, infoSp)
                .putInt(KEY_BUTTON_SP, buttonSp)
                .putInt(KEY_COLOR_BG, colorBg)
                .putInt(KEY_COLOR_PANEL, colorPanel)
                .putInt(KEY_COLOR_TEXT_PRIMARY, colorTextPrimary)
                .putInt(KEY_COLOR_TEXT_SECONDARY, colorTextSecondary)
                .putInt(KEY_COLOR_RPM, colorRpm)
                .putInt(KEY_COLOR_PETROL, colorPetrol)
                .putInt(KEY_COLOR_CNG, colorCng)
                .putInt(KEY_COLOR_BUTTON, colorButton)
                .apply();
    }

    private void resetStyleDefaults() {
        rpmPanelDp = DEF_RPM_PANEL_DP;
        fuelPanelDp = DEF_FUEL_PANEL_DP;
        tripPanelDp = DEF_TRIP_PANEL_DP;
        panelWidthPct = DEF_PANEL_WIDTH_PCT;

        titleSp = DEF_TITLE_SP;
        gaugeValSp = DEF_GAUGE_VAL_SP;
        gaugeUnitSp = DEF_GAUGE_UNIT_SP;
        infoSp = DEF_INFO_SP;
        buttonSp = DEF_BUTTON_SP;

        colorBg = DEF_COLOR_BG;
        colorPanel = DEF_COLOR_PANEL;
        colorTextPrimary = DEF_COLOR_TEXT_PRIMARY;
        colorTextSecondary = DEF_COLOR_TEXT_SECONDARY;
        colorRpm = DEF_COLOR_RPM;
        colorPetrol = DEF_COLOR_PETROL;
        colorCng = DEF_COLOR_CNG;
        colorButton = DEF_COLOR_BUTTON;

        saveStylePreferences();
        applyAllCustomizations();
        Toast.makeText(this, "Dashboard style reset to defaults", Toast.LENGTH_SHORT).show();
    }

    private void applyAllCustomizations() {
        // 1. Background & Panel Colors
        scrollRoot.setBackgroundColor(colorBg);
        panelRpm.setBackgroundColor(colorPanel);
        panelFuel.setBackgroundColor(colorPanel);
        panelTrip.setBackgroundColor(colorPanel);

        // 2. Panel Dimensions (Height + Width %)
        applyPanelDimensions(panelRpm, rpmPanelDp);
        applyPanelDimensions(panelFuel, fuelPanelDp);
        applyPanelDimensions(panelTrip, tripPanelDp);

        // 3. Text Colors
        boolean isCng = (selectedFuel == SelectedFuel.CNG);
        int activeFuelColor = isCng ? colorCng : colorPetrol;

        tvRpmTitle.setTextColor(colorRpm);
        tvFuelGaugeTitle.setText(isCng ? R.string.dash_fuel_title_cng : R.string.dash_fuel_title_petrol);
        tvFuelGaugeTitle.setTextColor(activeFuelColor);

        tvTripSummary.setTextColor(colorTextPrimary);
        tvLiveStatus.setTextColor(colorTextSecondary);
        tvTripCombined.setTextColor(colorTextSecondary);

        int handleTint = (colorTextSecondary & 0x00FFFFFF) | 0x99000000;
        handleRpm.setTextColor(handleTint);
        handleFuel.setTextColor(handleTint);
        handleTrip.setTextColor(handleTint);

        // 4. Button Colors & Contrast
        btnModePetrol.setBackgroundColor(isCng ? colorPanel : darkenColor(colorPetrol, 0.55f));
        btnModeCng.setBackgroundColor(isCng ? darkenColor(colorCng, 0.55f) : colorPanel);
        btnCustomize.setBackgroundColor(colorButton);
        btnResetTrip.setBackgroundColor(colorButton);

        btnModePetrol.setTextColor(colorTextPrimary);
        btnModeCng.setTextColor(colorTextPrimary);
        btnCustomize.setTextColor(colorTextPrimary);
        btnResetTrip.setTextColor(colorTextPrimary);

        // 5. Font Sizes for ALL Text Items
        tvRpmTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp);
        tvFuelGaugeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp);

        tvLiveStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(9f, infoSp - 1f));
        tvTripSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, infoSp);
        tvTripCombined.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.max(9f, infoSp - 2f));

        btnModePetrol.setTextSize(TypedValue.COMPLEX_UNIT_SP, buttonSp);
        btnModeCng.setTextSize(TypedValue.COMPLEX_UNIT_SP, buttonSp);
        btnCustomize.setTextSize(TypedValue.COMPLEX_UNIT_SP, buttonSp);
        btnResetTrip.setTextSize(TypedValue.COMPLEX_UNIT_SP, buttonSp);

        // 6. Gauge Colors & Font Sizes
        applyGaugeStyle(gaugeRpm, colorRpm);
        applyGaugeStyle(gaugeFuel, activeFuelColor);

        try {
            gaugeFuel.setUnit(getString(isCng ? R.string.dash_unit_kmkg : R.string.dash_unit_kml));
            gaugeFuel.setMaxSpeed(isCng ? MAX_CNG_KMKG : MAX_PETROL_KML);
        } catch (Throwable ignored) {}

        updateSummaryViews(lastSpeedKmh, lastFuelRatePerHour);
    }

    private void applyPanelDimensions(LinearLayout panel, int heightDp) {
        ViewGroup.LayoutParams lp = panel.getLayoutParams();
        lp.height = dpToPx(heightDp);
        if (panelWidthPct >= 100 || contentRoot.getWidth() <= 0) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        } else {
            int usableWidth = contentRoot.getWidth() - contentRoot.getPaddingLeft() - contentRoot.getPaddingRight();
            lp.width = Math.max(dpToPx(200), (usableWidth * panelWidthPct) / 100);
        }
        panel.setLayoutParams(lp);
    }

    private void applyGaugeStyle(AwesomeSpeedometer gauge, int accentColor) {
        if (gauge == null) return;
        try {
            gauge.setSpeedometerColor(accentColor);
            gauge.setTrianglesColor(accentColor);
            gauge.setBackgroundCircleColor((accentColor & 0x00FFFFFF) | 0x22000000);
            gauge.setSpeedTextColor(colorTextPrimary);
            gauge.setUnitTextColor(accentColor);
            gauge.setTextColor(colorTextSecondary);
            gauge.setSpeedTextSize(spToPx(gaugeValSp));
            gauge.setUnitTextSize(spToPx(gaugeUnitSp));
            gauge.setTextSize(spToPx(gaugeUnitSp));
            gauge.invalidate();
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------
    // Customization Menus (Panel Sizes, Font Sizes, Colors)
    // ------------------------------------------------------------------

    private void showCustomizeMenu() {
        String[] options = {
            "Speed & RPM Warning Limits",
            "Resize Panels (Height & Width)",
            "Change Font Sizes (All Items)",
            "Change Colors (All Items)",
            "Reset Style & Sizes to Defaults"
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.dash_customize_title)
                .setItems(options, (d, which) -> {
                    if (which == 0 && alertMonitor != null) alertMonitor.showSettingsDialog(this, null);
                    else if (which == 1) showPanelSizeDialog();
                    else if (which == 2) showFontSizeDialog();
                    else if (which == 3) showColorMenu();
                    else resetStyleDefaults();
                })
                .setNegativeButton(R.string.dash_close, null)
                .show();
    }

    private void showPanelSizeDialog() {
        ScrollView sc = new ScrollView(this);
        LinearLayout box = createDialogContainer();

        addSliderRow(box, "RPM Panel Height", "dp", 140, 440, rpmPanelDp, val -> {
            rpmPanelDp = val;
            applyPanelDimensions(panelRpm, rpmPanelDp);
        });
        addSliderRow(box, "Fuel Panel Height", "dp", 160, 460, fuelPanelDp, val -> {
            fuelPanelDp = val;
            applyPanelDimensions(panelFuel, fuelPanelDp);
        });
        addSliderRow(box, "Trip Panel Height", "dp", 100, 320, tripPanelDp, val -> {
            tripPanelDp = val;
            applyPanelDimensions(panelTrip, tripPanelDp);
        });
        addSliderRow(box, "All Panels Width", "%", 60, 100, panelWidthPct, val -> {
            panelWidthPct = val;
            applyAllCustomizations();
        });

        sc.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("Resize Dashboard Panels")
                .setMessage("Tip: You can also drag the bottom bar of any panel directly on screen.")
                .setView(sc)
                .setPositiveButton(R.string.dash_close, (d, w) -> saveStylePreferences())
                .show();
    }

    private void showFontSizeDialog() {
        ScrollView sc = new ScrollView(this);
        LinearLayout box = createDialogContainer();

        addSliderRow(box, "Panel Titles", "sp", 10, 32, titleSp, val -> {
            titleSp = val;
            applyAllCustomizations();
        });
        addSliderRow(box, "Gauge Value Numbers", "sp", 12, 42, gaugeValSp, val -> {
            gaugeValSp = val;
            applyAllCustomizations();
        });
        addSliderRow(box, "Gauge Units & Scale", "sp", 8, 24, gaugeUnitSp, val -> {
            gaugeUnitSp = val;
            applyAllCustomizations();
        });
        addSliderRow(box, "Status & Trip Summary", "sp", 10, 28, infoSp, val -> {
            infoSp = val;
            applyAllCustomizations();
        });
        addSliderRow(box, "Buttons & Fuel Toggle", "sp", 10, 24, buttonSp, val -> {
            buttonSp = val;
            applyAllCustomizations();
        });

        sc.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("Font Sizes (All Items)")
                .setView(sc)
                .setPositiveButton(R.string.dash_close, (d, w) -> saveStylePreferences())
                .show();
    }

    private void showColorMenu() {
        String[] targets = {
            "Screen Background Color",
            "Panel / Card Background Color",
            "Main Text & Gauge Value Color",
            "Secondary Text & Scale Color",
            "Engine RPM Accent Color",
            "Petrol Mode Accent Color",
            "CNG Mode Accent Color",
            "Action Buttons Color"
        };
        new AlertDialog.Builder(this)
                .setTitle("Select Item to Recolor")
                .setItems(targets, (d, which) -> {
                    switch (which) {
                        case 0: pickColor("Screen Background", colorBg, c -> colorBg = c); break;
                        case 1: pickColor("Panel Background", colorPanel, c -> colorPanel = c); break;
                        case 2: pickColor("Main Text & Values", colorTextPrimary, c -> colorTextPrimary = c); break;
                        case 3: pickColor("Secondary Text & Scale", colorTextSecondary, c -> colorTextSecondary = c); break;
                        case 4: pickColor("Engine RPM Accent", colorRpm, c -> colorRpm = c); break;
                        case 5: pickColor("Petrol Accent", colorPetrol, c -> colorPetrol = c); break;
                        case 6: pickColor("CNG Accent", colorCng, c -> colorCng = c); break;
                        default: pickColor("Buttons Color", colorButton, c -> colorButton = c); break;
                    }
                })
                .setNegativeButton(R.string.dash_close, null)
                .show();
    }

    private void pickColor(String title, int currentColor, IntConsumer onPicked) {
        ScrollView sc = new ScrollView(this);
        LinearLayout box = createDialogContainer();

        // Preset color swatches
        for (int i = 0; i < PRESET_COLOR_NAMES.length; i++) {
            final int swatchColor = PRESET_COLORS[i];
            TextView row = new TextView(this);
            row.setText(String.format(Locale.US, "%s  (#%06X)", PRESET_COLOR_NAMES[i], (0xFFFFFF & swatchColor)));
            row.setBackgroundColor(swatchColor);
            row.setTextColor(isColorDark(swatchColor) ? Color.WHITE : Color.BLACK);
            row.setPadding(dpToPx(14), dpToPx(10), dpToPx(14), dpToPx(10));
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dpToPx(6);
            row.setLayoutParams(lp);
            row.setOnClickListener(v -> {
                onPicked.accept(swatchColor);
                saveStylePreferences();
                applyAllCustomizations();
                Toast.makeText(this, title + " updated", Toast.LENGTH_SHORT).show();
            });
            box.addView(row);
        }

        // Custom HEX input
        TextView tvHex = new TextView(this);
        tvHex.setText("Or enter custom HEX color (e.g. #FF5722):");
        tvHex.setPadding(0, dpToPx(8), 0, dpToPx(4));
        box.addView(tvHex);

        EditText etHex = new EditText(this);
        etHex.setText(String.format(Locale.US, "#%06X", (0xFFFFFF & currentColor)));
        etHex.setSingleLine(true);
        box.addView(etHex);

        sc.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("Color: " + title)
                .setView(sc)
                .setPositiveButton("Apply HEX", (d, w) -> {
                    try {
                        String raw = etHex.getText().toString().trim();
                        if (!raw.startsWith("#")) raw = "#" + raw;
                        int parsed = Color.parseColor(raw);
                        onPicked.accept(parsed);
                        saveStylePreferences();
                        applyAllCustomizations();
                    } catch (Exception e) {
                        Toast.makeText(this, "Invalid HEX format (use #RRGGBB)", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.dash_close, null)
                .show();
    }

    private LinearLayout createDialogContainer() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dpToPx(18);
        box.setPadding(pad, pad, pad, pad);
        return box;
    }

    private void addSliderRow(
            LinearLayout parent, String label, String unit, int min, int max, int current, IntConsumer onChange) {
        TextView tv = new TextView(this);
        tv.setText(String.format(Locale.US, "%s: %d %s", label, current, unit));
        tv.setPadding(0, dpToPx(8), 0, dpToPx(2));
        parent.addView(tv);

        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(Math.max(0, Math.min(max - min, current - min)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = min + progress;
                tv.setText(String.format(Locale.US, "%s: %d %s", label, val, unit));
                if (fromUser) onChange.accept(val);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        parent.addView(sb);
    }

    // ------------------------------------------------------------------
    // Live OBD Telemetry & Fuel Calculations (Alto 800 Petrol / CNG)
    // ------------------------------------------------------------------

    @Override
    protected void onResume() {
		if (alertMonitor != null) {
            alertMonitor.reloadPreferences();
            alertMonitor.resetLatch();
        }
        super.onResume();
        lastSampleMs = 0L;
        uiHandler.removeCallbacks(refreshTask);
        uiHandler.postDelayed(refreshTask, POLL_MS);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (alertMonitor != null) {
            alertMonitor.release();
        }
        uiHandler.removeCallbacks(refreshTask);
        detachPvListeners();
        if (fixedPidsApplied) {
            ObdProt.resetFixedPid();
            fixedPidsApplied = false;
        }
    }

    private void switchFuelMode(SelectedFuel next) {
        if (next == selectedFuel) return;
        selectedFuel = next;
        prefs.edit().putString(KEY_SELECTED_FUEL, selectedFuel.name()).apply();
        applyAllCustomizations();
        updateDashboard();
    }

    private void updateDashboard() {
        try {
            double rpm = 0.0;
            double speedKmh = 0.0;
            double mapKpa = 0.0;
            double iatC = 25.0;
            double mafGs = 0.0;
            double directFuelRateLh = 0.0;
            double stftPct = 0.0;
            double ltftPct = 0.0;
            boolean imperial = (EcuDataItem.cnvSystem == EcuDataItem.SYSTEM_IMPERIAL);

            if (ObdProt.PidPvs != null) {
                for (Object obj : ObdProt.PidPvs.values()) {
                    if (!(obj instanceof EcuDataPv)) continue;
                    EcuDataPv pv = (EcuDataPv) obj;
                    Object pidObj = pv.get(EcuDataPv.FID_PID);
                    Object valObj = pv.get(EcuDataPv.FID_VALUE);
                    if (!(pidObj instanceof Number) || !(valObj instanceof Number)) continue;

                    int pid = ((Number) pidObj).intValue();
                    double val = ((Number) valObj).doubleValue();

                    switch (pid) {
                        case 0x06: stftPct = val; break;
                        case 0x07: ltftPct = val; break;
                        case 0x0B: mapKpa = imperial ? (val * 3.38639) : val; break;
                        case 0x0C: rpm = val; break;
                        case 0x0D: speedKmh = imperial ? (val * 1.60934) : val; break;
                        case 0x0F: iatC = imperial ? ((val - 32.0) * 5.0 / 9.0) : val; break;
                        case 0x10: mafGs = imperial ? (val * 7.55987) : val; break;
                        case 0x5E: directFuelRateLh = val; break;
                        default: break;
                    }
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

            if (gaugeRpm != null && gaugeRpm.getWidth() > 0) {
                gaugeRpm.speedTo((float) Math.max(0.0, Math.min(MAX_RPM, rpm)));
            }
            if (gaugeFuel != null && gaugeFuel.getWidth() > 0) {
                gaugeFuel.speedTo((float) Math.max(0.0, Math.min(maxScale, instantEconomy)));
            }
			if (alertMonitor != null) {
                DrivingAlertMonitor.AlertState alert = alertMonitor.checkAndBeep(nowMs, speedKmh, rpm);
                if (alert.rpmExceeded) {
                    tvRpmTitle.setText(String.format(Locale.US, "⚠ HIGH RPM (>%d)", alertMonitor.getRpmLimit()));
                    tvRpmTitle.setTextColor(Color.parseColor("#FF1744"));
                } else {
                    tvRpmTitle.setText(R.string.dash_engine_rpm);
                    tvRpmTitle.setTextColor(colorRpm);
                }
                if (alert.speedExceeded) {
                    tvFuelGaugeTitle.setText(String.format(Locale.US, "⚠ OVERSPEED (>%d km/h)", alertMonitor.getSpeedLimitKmh()));
                    tvFuelGaugeTitle.setTextColor(Color.parseColor("#FF1744"));
                } else {
                    boolean isCng = (selectedFuel == SelectedFuel.CNG);
                    tvFuelGaugeTitle.setText(isCng ? R.string.dash_fuel_title_cng : R.string.dash_fuel_title_petrol);
                    tvFuelGaugeTitle.setTextColor(isCng ? colorCng : colorPetrol);
                }
            }
            updateSummaryViews(speedKmh, fuelRatePerHour);
        } catch (Throwable ignored) {}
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
        if (baseMaf <= 0.0) return 0.0;
        double trimMultiplier = 1.0 + Math.max(-0.25, Math.min(0.25, (stftPct + ltftPct) / 100.0));
        return baseMaf * trimMultiplier;
    }

    private double computeFuelRatePerHour(SelectedFuel mode, double directFuelRateLh, double effectiveMafGs) {
        if (mode == SelectedFuel.PETROL && directFuelRateLh > 0.01) {
            return directFuelRateLh;
        }
        if (effectiveMafGs <= 0.0) return 0.0;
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

    // ------------------------------------------------------------------
    // Utility Helpers
    // ------------------------------------------------------------------

    private int dpToPx(int dp) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, dm));
    }

    private int pxToDp(int px) {
        float density = getResources().getDisplayMetrics().density;
        return Math.round(px / (density > 0f ? density : 1f));
    }

    private float spToPx(int sp) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, sp, getResources().getDisplayMetrics());
    }

    private int darkenColor(int color, float factor) {
        int r = Math.round(Color.red(color) * factor);
        int g = Math.round(Color.green(color) * factor);
        int b = Math.round(Color.blue(color) * factor);
        return Color.rgb(Math.max(0, Math.min(255, r)),
                Math.max(0, Math.min(255, g)),
                Math.max(0, Math.min(255, b)));
    }

    private boolean isColorDark(int color) {
        double luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0;
        return luminance < 0.55;
    }
}