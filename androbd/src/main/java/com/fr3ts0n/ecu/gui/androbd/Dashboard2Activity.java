package com.fr3ts0n.ecu.gui.androbd;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Outline;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.fr3ts0n.ecu.EcuDataItem;
import com.fr3ts0n.ecu.EcuDataPv;
import com.fr3ts0n.ecu.prot.obd.ElmProt;
import com.fr3ts0n.ecu.prot.obd.ObdProt;
import com.fr3ts0n.pvs.PvChangeEvent;
import com.fr3ts0n.pvs.PvChangeListener;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fullscreen landscape 3-dial instrument cluster ("Dashboard 2")
 * with native Canvas OpenStreetMap navigation, multi-result destination search,
 * turn-by-turn banners, and 2-stage Bluetooth stall/disconnect recovery.
 */
public class Dashboard2Activity extends AppCompatActivity
        implements Dashboard2ClusterView.InteractionListener, LocationListener {

    private static final String PREFS = "alto_dashboard2_prefs";
    private static final String KEY_CNG_MODE = "cng_mode";
    private static final String KEY_ODO_KM = "odometer_km";
    private static final String KEY_TRIP_A_KM = "trip_a_km";
    private static final String KEY_PETROL_DIST = "petrol_dist_km";
    private static final String KEY_PETROL_USED = "petrol_used_l";
    private static final String KEY_CNG_DIST = "cng_dist_km";
    private static final String KEY_CNG_USED = "cng_used_kg";
    private static final String KEY_DEST_NAME = "dest_name";
    private static final String KEY_DEST_LAT = "dest_lat";
    private static final String KEY_DEST_LON = "dest_lon";

    private static final int REQ_LOCATION_PERM = 4021;

    // Alto 800 (796 cc, 3-cyl F8D) fuel math constants
    private static final double ENGINE_DISPLACEMENT_L = 0.796;
    private static final double VOLUMETRIC_EFFICIENCY_PCT = 82.0;
    private static final double M_AIR = 28.97;
    private static final double R_GAS = 8.314;
    private static final double AFR_PETROL = 14.7;
    private static final double PETROL_DENSITY_GL = 745.0;
    private static final double AFR_CNG = 17.2;

    private static final long POLL_MS = 250L;
    private static final long MAX_GAP_MS = 10_000L;

    // Watchdog thresholds for Bluetooth freeze/disconnect recovery
    private static final long STALE_SOFT_RESET_MS = 6_000L;
    private static final long STALE_BT_RECONNECT_MS = 14_000L;
    private static final long RECONNECT_COOLDOWN_MS = 10_000L;
	
	private void syncAlertConfigToState() {
        if (alertMonitor == null) return;
        state.speedAlertEnabled = alertMonitor.isSpeedAlertEnabled();
        state.rpmAlertEnabled = alertMonitor.isRpmAlertEnabled();
        state.speedLimitKmh = alertMonitor.getSpeedLimitKmh();
        state.rpmLimit = alertMonitor.getRpmLimit();
        state.soundEnabled = alertMonitor.isSoundEnabled();
    }

    @Override
    public void onAlertLimitClicked() {
        if (alertMonitor != null) {
            alertMonitor.showSettingsDialog(this, () -> {
                syncAlertConfigToState();
                clusterView.updateData(state);
            });
        }
    }
    // Strictly sorted ascending for ObdProt.setFixedPid binarySearch
    private static final int[] DASH2_PIDS = {
        0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x42, 0x5E
    };

    private static class PlaceOption {
        final String shortTitle;
        final String displayLabel;
        final double lat;
        final double lon;

        PlaceOption(String shortTitle, String displayLabel, double lat, double lon) {
            this.shortTitle = shortTitle;
            this.displayLabel = displayLabel;
            this.lat = lat;
            this.lon = lon;
        }
    }

    private static class NavStep {
        final String arrow;
        final String action;
        final String roadName;
        final double lat;
        final double lon;

        NavStep(String arrow, String action, String roadName, double lat, double lon) {
            this.arrow = arrow;
            this.action = action;
            this.roadName = roadName;
            this.lat = lat;
            this.lon = lon;
        }
    }

    private SharedPreferences prefs;
    private Dashboard2ClusterView clusterView;
	private DrivingAlertMonitor alertMonitor;
    private FrameLayout mapContainer;
    private CircularMapView mapView;
    private TextView tvMapBanner;
    private TextView tvMapEta;
    private TextView btnRecenterNav;

    private final Dashboard2ClusterView.ClusterData state = new Dashboard2ClusterView.ClusterData();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newCachedThreadPool();

    // OBD polling & stall watchdog state
    private final AtomicInteger rxCount = new AtomicInteger(0);
    private volatile long lastPacketMs = 0L;
    private long lastSoftKickMs = 0L;
    private long lastReconnectTriggerMs = 0L;
    private final List<EcuDataPv> attachedPvs = new ArrayList<>();
    private boolean fixedPidsApplied = false;

    // Trip & fuel accumulators
    private long lastSampleMs = 0L;
    private long lastSaveMs = 0L;
    private double petrolDistKm = 0.0;
    private double petrolUsedL = 0.0;
    private double cngDistKm = 0.0;
    private double cngUsedKg = 0.0;

    // Live GPS, Search & Turn-by-Turn Navigation state
    private LocationManager locationManager;
    private boolean followCarMode = true;
    private boolean pendingRouteOnGps = false;
    private double currLat = Double.NaN;
    private double currLon = Double.NaN;
    private float currBearing = 0f;
	private double prevGpsLat = Double.NaN;
    private double prevGpsLon = Double.NaN;
    private double gpsSpeedKmh = 0.0;
    private boolean autoSwitchToNavOnDrive = false;

    private String destName = "";
    private double destLat = Double.NaN;
    private double destLon = Double.NaN;
    private long lastRouteFetchMs = 0L;
    private double lastRouteDistKm = Double.NaN;
    private double lastRouteEtaMin = Double.NaN;
    private final List<NavStep> navSteps = new ArrayList<>();
    private int currentStepIdx = 0;
    private final AtomicInteger searchSeq = new AtomicInteger(0);

    private final PvChangeListener pvListener = new PvChangeListener() {
        @Override
        public void pvChanged(PvChangeEvent event) {
            rxCount.incrementAndGet();
            lastPacketMs = System.currentTimeMillis();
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
		alertMonitor = new DrivingAlertMonitor(this);
        syncAlertConfigToState();
        loadPersistedState();

        clusterView = findViewById(R.id.dashboard2_cluster);
        mapContainer = findViewById(R.id.right_map_container);
        mapView = findViewById(R.id.right_map_view);
        tvMapBanner = findViewById(R.id.tv_map_banner);
        tvMapEta = findViewById(R.id.tv_map_eta);
        btnRecenterNav = findViewById(R.id.btn_recenter_nav);

        clusterView.setInteractionListener(this);
        clusterView.updateData(state);

        findViewById(R.id.btn_set_dest).setOnClickListener(v -> showDestinationDialog());
        findViewById(R.id.btn_toggle_ecu).setOnClickListener(v -> onRightDialClicked());
        findViewById(R.id.btn_map_zoom_in).setOnClickListener(v -> {
            if (mapView != null) mapView.zoomIn();
        });
        findViewById(R.id.btn_map_zoom_out).setOnClickListener(v -> {
            if (mapView != null) mapView.zoomOut();
        });
        tvMapBanner.setOnClickListener(v -> showDestinationDialog());
        if (tvMapEta != null) {
            tvMapEta.setOnClickListener(v -> showDestinationDialog());
        }
        if (btnRecenterNav != null) {
            btnRecenterNav.setOnClickListener(v -> toggleNavCameraMode());
        }

        if (!Double.isNaN(destLat) && !Double.isNaN(destLon) && mapView != null) {
            mapView.setDestination(destLat, destLon, true);
            pendingRouteOnGps = true;
        }

        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        updateMapBannerText();
    }
	private double getEffectiveSpeedKmh() {
        return (state.connected && state.speedKmh > 0.5) ? state.speedKmh : gpsSpeedKmh;
    }

    private double getNextTurnDistanceM() {
        if (navSteps.isEmpty() || currentStepIdx >= navSteps.size() || Double.isNaN(currLat)) {
            return Double.NaN;
        }
        NavStep next = navSteps.get(currentStepIdx);
        float[] d = new float[1];
        Location.distanceBetween(currLat, currLon, next.lat, next.lon, d);
        return d[0];
    }
    private void toggleNavCameraMode() {
        if (mapView == null) return;
        autoSwitchToNavOnDrive = false;
        followCarMode = !followCarMode;
        if (followCarMode) {
            if (btnRecenterNav != null) {
                btnRecenterNav.setText("NAV");
            }
            mapView.centerOnCar(16);
            mapView.updateNavigationDynamics(getEffectiveSpeedKmh(), getNextTurnDistanceM());
            Toast.makeText(this, "Navigation: Vertical Heading-Up + Auto-Zoom", Toast.LENGTH_SHORT).show();
        } else {
            if (btnRecenterNav != null) {
                btnRecenterNav.setText("FIT");
            }
            mapView.fitRouteBounds();
            Toast.makeText(this, "Navigation: Full Route View", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRightDialBoundsChanged(float cx, float cy, float innerR) {
        if (mapContainer == null || innerR <= 20f) return;
        int diameter = Math.round(innerR * 2f);
        int left = Math.round(cx - innerR);
        int top = Math.round(cy - innerR);

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mapContainer.getLayoutParams();
        if (lp.width != diameter || lp.height != diameter || lp.leftMargin != left || lp.topMargin != top) {
            lp.width = diameter;
            lp.height = diameter;
            lp.leftMargin = left;
            lp.topMargin = top;
            mapContainer.setLayoutParams(lp);
            mapContainer.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            mapContainer.setClipToOutline(true);
        }
        mapContainer.setVisibility(state.rightDialTelemetryMode ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onResume() {
		if (alertMonitor != null) {
          alertMonitor.reloadPreferences();
          alertMonitor.resetLatch();
          syncAlertConfigToState();
		}
        super.onResume();
        hideSystemBars();
        MainActivity.setKeepObdDataActive(true);
        lastSampleMs = 0L;
        lastPacketMs = System.currentTimeMillis();
        fixedPidsApplied = false;
        startLocationUpdates();
        ensureObdDataServiceRunning();
        uiHandler.removeCallbacks(refreshTask);
        uiHandler.post(refreshTask);
    }
    @Override
    protected void onPause() {
        super.onPause();
        if (alertMonitor != null) {
            alertMonitor.release();
        }
        MainActivity.setKeepObdDataActive(false);
        uiHandler.removeCallbacks(refreshTask);
        stopLocationUpdates();
        persistState();
        detachPvListeners();
        if (fixedPidsApplied) {
            ObdProt.resetFixedPid();
            fixedPidsApplied = false;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (alertMonitor != null) {
            alertMonitor.release();
        }
        ioExecutor.shutdownNow();
        if (mapView != null) {
            mapView.shutdown();
        }
    }

    // ------------------------------------------------------------------
    // Live GPS Location (Fused + GPS + Network + Passive)
    // ------------------------------------------------------------------

    private void startLocationUpdates() {
        if (locationManager == null) return;
        boolean fineOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarseOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fineOk && !coarseOk) {
            tvMapBanner.setText("Tap DEST to allow GPS");
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                    REQ_LOCATION_PERM);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 31 && locationManager.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 1500L, 3f, this);
            }
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 3f, this);
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 10f, this);
            }
            refreshBestLastKnownLocation();
        } catch (SecurityException ignored) {}
    }

    private void refreshBestLastKnownLocation() {
        if (locationManager == null) return;
        boolean fineOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarseOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fineOk && !coarseOk) return;

        String[] providers = (Build.VERSION.SDK_INT >= 31)
                ? new String[]{LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}
                : new String[]{LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};

        Location best = null;
        for (String p : providers) {
            try {
                Location loc = locationManager.getLastKnownLocation(p);
                if (loc != null && (best == null || loc.getTime() > best.getTime())) {
                    best = loc;
                }
            } catch (SecurityException ignored) {
                return;
            } catch (Exception ignored) {
                // Provider unavailable on this device
            }
        }
        if (best != null) {
            onLocationChanged(best);
        }
    }

    private void stopLocationUpdates() {
        if (locationManager != null) {
            try {
                locationManager.removeUpdates(this);
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOCATION_PERM) {
            startLocationUpdates();
        }
    }

	@Override
    public void onLocationChanged(@NonNull Location loc) {
        double newLat = loc.getLatitude();
        double newLon = loc.getLongitude();
        if (loc.hasSpeed()) {
            gpsSpeedKmh = Math.max(0.0, loc.getSpeed() * 3.6);
        }

        if (loc.hasBearing() && loc.getSpeed() > 1.0f) {
            currBearing = loc.getBearing();
        } else if (!Double.isNaN(prevGpsLat) && !Double.isNaN(prevGpsLon)) {
            float[] res = new float[2];
            Location.distanceBetween(prevGpsLat, prevGpsLon, newLat, newLon, res);
            if (res[0] >= 2.5f) {
                currBearing = (res[1] + 360f) % 360f;
            }
        }

        if (Double.isNaN(prevGpsLat)) {
            prevGpsLat = newLat;
            prevGpsLon = newLon;
        } else {
            float[] moved = new float[1];
            Location.distanceBetween(prevGpsLat, prevGpsLon, newLat, newLon, moved);
            if (moved[0] >= 2.5f) {
                prevGpsLat = newLat;
                prevGpsLon = newLon;
            }
        }

        currLat = newLat;
        currLon = newLon;

        double effectiveSpeed = getEffectiveSpeedKmh();
        if (!followCarMode && autoSwitchToNavOnDrive && effectiveSpeed >= 10.0) {
            followCarMode = true;
            autoSwitchToNavOnDrive = false;
            if (btnRecenterNav != null) {
                btnRecenterNav.setText("NAV");
            }
        }

        updateActiveNavStep();
        if (mapView != null) {
            mapView.setCarLocation(currLat, currLon, currBearing, followCarMode);
            mapView.updateNavigationDynamics(effectiveSpeed, getNextTurnDistanceM());
        }
        updateMapBannerText();

        if (!Double.isNaN(destLat)) {
            long now = System.currentTimeMillis();
            boolean needRoadRoute = (mapView != null && !mapView.hasRoadRoute());
            long retryInterval = needRoadRoute ? 10_000L : 25_000L;
            if (pendingRouteOnGps || (now - lastRouteFetchMs > retryInterval)) {
                boolean fitFirst = !followCarMode && (pendingRouteOnGps || needRoadRoute);
                pendingRouteOnGps = false;
                fetchDrivingRouteAsync(fitFirst);
            }
        }
    }

    @Override public void onProviderEnabled(@NonNull String provider) { startLocationUpdates(); }
    @Override public void onProviderDisabled(@NonNull String provider) {}
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

    // ------------------------------------------------------------------
    // Multi-Option Destination Search Dialog (Live Suggestions + Picker)
    // ------------------------------------------------------------------

    private void showDestinationDialog() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 16, 36, 10);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);

        final EditText etDest = new EditText(this);
        etDest.setHint("Search destination (e.g., SG Highway)");
        etDest.setSingleLine(true);
        if (!destName.isEmpty()) etDest.setText(destName);
        etDest.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        searchRow.addView(etDest);

        Button btnSearch = new Button(this);
        btnSearch.setText("Search");
        searchRow.addView(btnSearch);
        root.addView(searchRow);

        final TextView tvSearchStatus = new TextView(this);
        tvSearchStatus.setText("Type 3+ characters to see matching places");
        tvSearchStatus.setTextSize(12f);
        tvSearchStatus.setTextColor(Color.parseColor("#64748B"));
        tvSearchStatus.setPadding(4, 6, 4, 6);
        root.addView(tvSearchStatus);

        final List<PlaceOption> options = new ArrayList<>();
        final List<String> displayRows = new ArrayList<>();
        final ArrayAdapter<String> listAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_list_item_1, displayRows);

        final ListView listView = new ListView(this);
        listView.setAdapter(listAdapter);
        int listHeightPx = Math.round(165f * getResources().getDisplayMetrics().density);
        listView.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, listHeightPx));
        root.addView(listView);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("Select Destination")
                .setView(root)
                .setNegativeButton("Close", null);

        if (!Double.isNaN(destLat)) {
            builder.setNeutralButton("Clear / Google Maps", (d, w) -> showDestinationOptions());
        }

        final AlertDialog dialog = builder.create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        final Runnable[] pendingDebounce = new Runnable[1];
        final Runnable triggerSearch = () -> {
            String q = etDest.getText().toString().trim();
            if (q.length() < 2) {
                tvSearchStatus.setText("Enter at least 2 characters to search");
                return;
            }
            int seq = searchSeq.incrementAndGet();
            tvSearchStatus.setText("Searching places for \"" + q + "\"...");
            searchPlaceOptionsAsync(q, seq, foundList -> {
                if (seq != searchSeq.get() || !dialog.isShowing()) return;
                options.clear();
                displayRows.clear();
                options.addAll(foundList);
                for (PlaceOption p : foundList) {
                    displayRows.add(p.displayLabel);
                }
                listAdapter.notifyDataSetChanged();
                if (foundList.isEmpty()) {
                    tvSearchStatus.setText("No matches found. Try adding city name (e.g., Ahmedabad).");
                } else {
                    tvSearchStatus.setText("Found " + foundList.size() + " options — tap one to start navigation:");
                }
            });
        };

        btnSearch.setOnClickListener(v -> {
            if (pendingDebounce[0] != null) uiHandler.removeCallbacks(pendingDebounce[0]);
            triggerSearch.run();
        });

        etDest.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (pendingDebounce[0] != null) uiHandler.removeCallbacks(pendingDebounce[0]);
                String text = s.toString().trim();
                if (text.length() >= 3) {
                    pendingDebounce[0] = triggerSearch;
                    uiHandler.postDelayed(triggerSearch, 550L);
                }
            }
        });

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= options.size()) return;
            PlaceOption chosen = options.get(position);
            dialog.dismiss();
            selectDestinationAndStartNav(chosen);
        });

        dialog.show();
        if (!etDest.getText().toString().trim().isEmpty()) {
            triggerSearch.run();
        }
    }

    private interface PlaceResultsCallback {
        void onResults(List<PlaceOption> results);
    }

    private void searchPlaceOptionsAsync(final String query, final int seq, final PlaceResultsCallback callback) {
        ioExecutor.execute(() -> {
            List<PlaceOption> results = new ArrayList<>();
            try {
                StringBuilder urlSb = new StringBuilder(
                        "https://nominatim.openstreetmap.org/search?format=json&addressdetails=1&limit=8&q=")
                        .append(URLEncoder.encode(query, "UTF-8"));
                if (!Double.isNaN(currLat) && !Double.isNaN(currLon)) {
                    double dLon = 0.6, dLat = 0.6;
                    urlSb.append(String.format(Locale.US, "&viewbox=%.4f,%.4f,%.4f,%.4f",
                            currLon - dLon, currLat + dLat, currLon + dLon, currLat - dLat));
                }
                JSONArray arr = new JSONArray(httpGet(urlSb.toString()));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    double lat = o.getDouble("lat");
                    double lon = o.getDouble("lon");
                    String full = o.optString("display_name", query);
                    String[] parts = full.split(",");
                    String title = parts.length > 0 ? parts[0].trim() : query;
                    String sub = buildCompactAddress(parts);
                    String distTag = formatDistanceTag(lat, lon);
                    String label = title + (sub.isEmpty() ? "" : "\n" + sub) + distTag;
                    results.add(new PlaceOption(title, label, lat, lon));
                }
            } catch (Exception ignored) {}

            if (results.isEmpty() && Geocoder.isPresent()) {
                try {
                    Geocoder geo = new Geocoder(this, Locale.getDefault());
                    List<Address> list = geo.getFromLocationName(query, 6);
                    if (list != null) {
                        for (Address a : list) {
                            double lat = a.getLatitude();
                            double lon = a.getLongitude();
                            String line0 = a.getAddressLine(0);
                            String title = (a.getFeatureName() != null && !a.getFeatureName().isEmpty())
                                    ? a.getFeatureName() : query;
                            String label = (line0 != null ? line0 : title) + formatDistanceTag(lat, lon);
                            results.add(new PlaceOption(title, label, lat, lon));
                        }
                    }
                } catch (Exception ignored) {}
            }

            uiHandler.post(() -> {
                if (seq == searchSeq.get()) {
                    callback.onResults(results);
                }
            });
        });
    }

    private String buildCompactAddress(String[] parts) {
        StringBuilder sb = new StringBuilder();
        int max = Math.min(parts.length, 4);
        for (int i = 1; i < max; i++) {
            String p = parts[i].trim();
            if (!p.isEmpty()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(p);
            }
        }
        return sb.toString();
    }

    private String formatDistanceTag(double lat, double lon) {
        if (Double.isNaN(currLat) || Double.isNaN(currLon)) return "";
        float[] res = new float[1];
        Location.distanceBetween(currLat, currLon, lat, lon, res);
        return String.format(Locale.US, "  (%.1f km)", res[0] / 1000.0);
    }

    private void selectDestinationAndStartNav(PlaceOption chosen) {
        destName = chosen.shortTitle;
        destLat = chosen.lat;
        destLon = chosen.lon;
        lastRouteFetchMs = 0L;
        lastRouteDistKm = Double.NaN;
        lastRouteEtaMin = Double.NaN;
        navSteps.clear();
        currentStepIdx = 0;
        followCarMode = false; // Show full route overview first
        boolean alreadyDriving = (getEffectiveSpeedKmh() >= 8.0);
		followCarMode = alreadyDriving;
		autoSwitchToNavOnDrive = !alreadyDriving;
		if (btnRecenterNav != null) {
			 btnRecenterNav.setText(followCarMode ? "NAV" : "FIT");
		}

        state.rightDialTelemetryMode = false;
        if (mapContainer != null) mapContainer.setVisibility(View.VISIBLE);
        clusterView.updateData(state);

        persistState();

        if (Double.isNaN(currLat)) {
            refreshBestLastKnownLocation();
        }

        if (mapView != null) {
            mapView.setRoutePoints(null, false);
            mapView.setDestination(destLat, destLon, Double.isNaN(currLat));
            if (!Double.isNaN(currLat)) {
                mapView.fitRouteBounds();
            }
        }

        if (Double.isNaN(currLat)) {
            pendingRouteOnGps = true;
            tvMapBanner.setText("Waiting GPS for route...");
            if (tvMapEta != null) {
                tvMapEta.setText("Dest: " + shortName(destName));
                tvMapEta.setVisibility(View.VISIBLE);
            }
            Toast.makeText(this, "Destination set: " + destName + " (waiting for GPS fix)", Toast.LENGTH_LONG).show();
        } else {
            pendingRouteOnGps = false;
            tvMapBanner.setText("Calculating route...");
            fetchDrivingRouteAsync(!followCarMode);
        }
    }

    private void showDestinationOptions() {
        String[] opts = {"Open Turn-by-Turn in Google Maps", "Clear Active Destination"};
        new AlertDialog.Builder(this).setTitle(destName).setItems(opts, (d, i) -> {
            if (i == 0 && !Double.isNaN(destLat)) {
                Uri uri = Uri.parse(String.format(Locale.US, "google.navigation:q=%.6f,%.6f", destLat, destLon));
                Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                intent.setPackage("com.google.android.apps.maps");
                try {
                    startActivity(intent);
                } catch (Exception e) {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse(String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", destLat, destLon))));
                }
            } else {
                destName = "";
                destLat = Double.NaN;
                destLon = Double.NaN;
                lastRouteDistKm = Double.NaN;
                lastRouteEtaMin = Double.NaN;
                navSteps.clear();
                currentStepIdx = 0;
                pendingRouteOnGps = false;
                followCarMode = true;
                if (btnRecenterNav != null) btnRecenterNav.setText("NAV");
                persistState();
                if (mapView != null) mapView.clearRoute();
                updateMapBannerText();
            }
        }).show();
    }

    // ------------------------------------------------------------------
    // OSRM Turn-by-Turn Route Fetching (Dual Endpoint + Direct Fallback)
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 3-Engine Road Routing (OSRM Primary -> OSRM DE -> Valhalla Auto)
    // ------------------------------------------------------------------

    private static class RouteResult {
        final double distKm;
        final double etaMin;
        final List<double[]> points;
        final List<NavStep> steps;

        RouteResult(double distKm, double etaMin, List<double[]> points, List<NavStep> steps) {
            this.distKm = distKm;
            this.etaMin = etaMin;
            this.points = points;
            this.steps = steps;
        }
    }

    private void fetchDrivingRouteAsync(final boolean fitRouteNow) {
        if (Double.isNaN(currLat) || Double.isNaN(destLat)) return;
        lastRouteFetchMs = System.currentTimeMillis();
        final double sLat = currLat, sLon = currLon, dLat = destLat, dLon = destLon;

        ioExecutor.execute(() -> {
            String lastErr = "No route";
            RouteResult result = null;

            // 1. OSRM Primary + OSRM Germany Mirror
            String[] osrmUrls = {
                String.format(Locale.US,
                        "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true",
                        sLon, sLat, dLon, dLat),
                String.format(Locale.US,
                        "https://routing.openstreetmap.de/routed-car/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true",
                        sLon, sLat, dLon, dLat)
            };

            for (String url : osrmUrls) {
                try {
                    result = parseOsrmResponse(httpGet(url));
                    if (result != null && result.points.size() >= 2) break;
                } catch (Exception e) {
                    lastErr = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
            }

            // 2. Fallback: Valhalla Auto Router (500m road snapping for landmarks like Atal Bridge)
            if (result == null || result.points.size() < 2) {
                try {
                    result = fetchValhallaRoute(sLat, sLon, dLat, dLon);
                } catch (Exception e) {
                    lastErr = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
            }

            final RouteResult finalRes = result;
            final String finalErr = lastErr;

            uiHandler.post(() -> {
                if (finalRes == null || finalRes.points.size() < 2) {
                    float[] direct = new float[1];
                    Location.distanceBetween(sLat, sLon, dLat, dLon, direct);
                    lastRouteDistKm = direct[0] / 1000.0;
                    lastRouteEtaMin = Double.NaN;
                    if (mapView != null) {
                        mapView.setRoutePoints(null, false);
                        mapView.setDestination(dLat, dLon, false);
                        if (fitRouteNow) mapView.fitRouteBounds();
                    }
                    updateMapBannerText();
                    if (fitRouteNow) {
                        Toast.makeText(this, "Road route unavailable (" + finalErr + ")", Toast.LENGTH_LONG).show();
                    }
                    return;
                }

                lastRouteDistKm = finalRes.distKm;
                lastRouteEtaMin = finalRes.etaMin;
                navSteps.clear();
                navSteps.addAll(finalRes.steps);
                currentStepIdx = (navSteps.size() > 1) ? 1 : 0;

                if (mapView != null) {
                    mapView.setDestination(dLat, dLon, false);
                    mapView.setRoutePoints(finalRes.points, fitRouteNow);
                }
                updateActiveNavStep();
                updateMapBannerText();
            });
        });
    }

    private RouteResult parseOsrmResponse(String jsonBody) throws Exception {
        JSONObject root = new JSONObject(jsonBody);
        JSONArray routes = root.optJSONArray("routes");
        if (routes == null || routes.length() == 0) return null;
        JSONObject routeObj = routes.getJSONObject(0);

        double distKm = routeObj.getDouble("distance") / 1000.0;
        double etaMin = routeObj.getDouble("duration") / 60.0;
        JSONArray coords = routeObj.getJSONObject("geometry").getJSONArray("coordinates");

        List<double[]> pts = new ArrayList<>(coords.length());
        for (int i = 0; i < coords.length(); i++) {
            JSONArray c = coords.getJSONArray(i);
            pts.add(new double[]{c.getDouble(1), c.getDouble(0)}); // [lat, lon]
        }

        List<NavStep> parsedSteps = new ArrayList<>();
        JSONArray legs = routeObj.optJSONArray("legs");
        if (legs != null && legs.length() > 0) {
            JSONArray steps = legs.getJSONObject(0).optJSONArray("steps");
            if (steps != null) {
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject st = steps.getJSONObject(i);
                    JSONObject man = st.optJSONObject("maneuver");
                    if (man == null) continue;
                    JSONArray locArr = man.optJSONArray("location");
                    if (locArr == null || locArr.length() < 2) continue;
                    double mLon = locArr.getDouble(0);
                    double mLat = locArr.getDouble(1);
                    String type = man.optString("type", "continue");
                    String mod = man.optString("modifier", "straight");
                    String road = st.optString("name", "");
                    parsedSteps.add(new NavStep(maneuverArrow(type, mod),
                            maneuverLabel(type, mod), road, mLat, mLon));
                }
            }
        }
        return new RouteResult(distKm, etaMin, pts, parsedSteps);
    }

    private RouteResult fetchValhallaRoute(double sLat, double sLon, double dLat, double dLon) throws Exception {
        JSONObject req = new JSONObject();
        JSONArray locs = new JSONArray();

        JSONObject start = new JSONObject();
        start.put("lat", sLat);
        start.put("lon", sLon);
        start.put("radius", 300);
        locs.put(start);

        JSONObject end = new JSONObject();
        end.put("lat", dLat);
        end.put("lon", dLon);
        end.put("radius", 500);
        locs.put(end);

        req.put("locations", locs);
        req.put("costing", "auto");
        req.put("units", "kilometers");

        String body = httpPostJson("https://valhalla1.openstreetmap.de/route", req.toString());
        JSONObject root = new JSONObject(body);
        JSONObject trip = root.optJSONObject("trip");
        if (trip == null) return null;

        JSONObject summary = trip.getJSONObject("summary");
        double distKm = summary.getDouble("length");
        double etaMin = summary.getDouble("time") / 60.0;

        JSONArray legs = trip.getJSONArray("legs");
        if (legs.length() == 0) return null;
        JSONObject leg = legs.getJSONObject(0);
        List<double[]> pts = decodePolyline6(leg.getString("shape"));
        if (pts.size() < 2) return null;

        List<NavStep> parsedSteps = new ArrayList<>();
        JSONArray maneuvers = leg.optJSONArray("maneuvers");
        if (maneuvers != null) {
            for (int i = 0; i < maneuvers.length(); i++) {
                JSONObject m = maneuvers.getJSONObject(i);
                int shapeIdx = m.optInt("begin_shape_index", 0);
                shapeIdx = Math.max(0, Math.min(pts.size() - 1, shapeIdx));
                double[] loc = pts.get(shapeIdx);
                int mType = m.optInt("type", 8);
                String road = "";
                JSONArray streets = m.optJSONArray("street_names");
                if (streets != null && streets.length() > 0) {
                    road = streets.optString(0, "");
                }
                parsedSteps.add(new NavStep(valhallaArrow(mType),
                        valhallaLabel(mType), road, loc[0], loc[1]));
            }
        }
        return new RouteResult(distKm, etaMin, pts, parsedSteps);
    }

    private List<double[]> decodePolyline6(String encoded) {
        List<double[]> pts = new ArrayList<>();
        int idx = 0;
        int len = encoded.length();
        long lat = 0;
        long lon = 0;

        while (idx < len) {
            int b;
            int shift = 0;
            long result = 0;
            do {
                b = encoded.charAt(idx++) - 63;
                result |= (long) (b & 0x1F) << shift;
                shift += 5;
            } while (b >= 0x20 && idx < len);
            long dlat = ((result & 1) != 0) ? ~(result >> 1) : (result >> 1);
            lat += dlat;

            if (idx >= len) break;
            shift = 0;
            result = 0;
            do {
                b = encoded.charAt(idx++) - 63;
                result |= (long) (b & 0x1F) << shift;
                shift += 5;
            } while (b >= 0x20 && idx < len);
            long dlon = ((result & 1) != 0) ? ~(result >> 1) : (result >> 1);
            lon += dlon;

            pts.add(new double[]{lat / 1e6, lon / 1e6});
        }
        return pts;
    }

    private String valhallaArrow(int type) {
        if (type == 4 || type == 5 || type == 6) return "★";
        if (type == 26 || type == 27) return "↻";
        if (type == 12 || type == 13) return "↶";
        if (type == 14 || type == 15 || type == 16 || type == 19 || type == 21 || type == 24) return "↰";
        if (type == 9 || type == 10 || type == 11 || type == 18 || type == 20 || type == 23) return "↱";
        return "↑";
    }

    private String valhallaLabel(int type) {
        if (type == 4 || type == 5 || type == 6) return "Arrive";
        if (type == 26 || type == 27) return "Roundabout";
        if (type == 12 || type == 13) return "U-turn";
        if (type == 16 || type == 19 || type == 24) return "Keep L";
        if (type == 9 || type == 18 || type == 23) return "Keep R";
        if (type == 14 || type == 15 || type == 21) return "Left";
        if (type == 10 || type == 11 || type == 20) return "Right";
        return "Straight";
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("User-Agent", "AltoOBD2-Android/1.0 (Android)");
        conn.setRequestProperty("Accept", "application/json");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new java.io.IOException("HTTP " + code);
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                return sb.toString();
            }
        } finally {
            conn.disconnect();
        }
    }

    private String httpPostJson(String urlStr, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("User-Agent", "AltoOBD2-Android/1.0 (Android)");
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json");
        try {
            byte[] payload = jsonBody.getBytes("UTF-8");
            try (java.io.OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new java.io.IOException("HTTP " + code);
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                return sb.toString();
            }
        } finally {
            conn.disconnect();
        }
    }
	
    private void updateActiveNavStep() {
        if (navSteps.isEmpty() || Double.isNaN(currLat)) return;
        float[] dist = new float[1];
        while (currentStepIdx < navSteps.size() - 1) {
            NavStep step = navSteps.get(currentStepIdx);
            Location.distanceBetween(currLat, currLon, step.lat, step.lon, dist);
            if (dist[0] < 35f) {
                currentStepIdx++;
            } else {
                break;
            }
        }
    }

    private void updateMapBannerText() {
        if (tvMapBanner == null) return;
        if (!Double.isNaN(destLat) && !Double.isNaN(currLat)) {
            if (!navSteps.isEmpty() && currentStepIdx < navSteps.size()) {
                NavStep next = navSteps.get(currentStepIdx);
                float[] d = new float[1];
                Location.distanceBetween(currLat, currLon, next.lat, next.lon, d);
                String distStr = (d[0] >= 1000f)
                        ? String.format(Locale.US, "%.1fkm", d[0] / 1000f)
                        : String.format(Locale.US, "%dm", Math.round(d[0] / 10f) * 10);
                String roadSuffix = (next.roadName != null && !next.roadName.isEmpty())
                        ? " · " + shortName(next.roadName) : "";
                tvMapBanner.setText(next.arrow + " " + next.action + " " + distStr + roadSuffix);
            } else {
                tvMapBanner.setText("Nav: " + shortName(destName));
            }

            if (tvMapEta != null) {
                if (!Double.isNaN(lastRouteDistKm) && !Double.isNaN(lastRouteEtaMin)) {
                    tvMapEta.setText(String.format(Locale.US, "%.1f km • %.0f min • %s",
                            lastRouteDistKm, lastRouteEtaMin, shortName(destName)));
                } else {
                    float[] res = new float[1];
                    Location.distanceBetween(currLat, currLon, destLat, destLon, res);
                    tvMapEta.setText(String.format(Locale.US, "%.1f km • %s",
                            res[0] / 1000.0, shortName(destName)));
                }
                tvMapEta.setVisibility(View.VISIBLE);
            }
        } else if (!Double.isNaN(currLat)) {
            tvMapBanner.setText(String.format(Locale.US, "GPS %.4f, %.4f", currLat, currLon));
            if (tvMapEta != null) tvMapEta.setVisibility(View.GONE);
        } else {
            tvMapBanner.setText(Double.isNaN(destLat) ? "GPS: Acquiring fix..." : "Waiting GPS for route...");
            if (tvMapEta != null) {
                if (!Double.isNaN(destLat)) {
                    tvMapEta.setText("Dest: " + shortName(destName));
                    tvMapEta.setVisibility(View.VISIBLE);
                } else {
                    tvMapEta.setVisibility(View.GONE);
                }
            }
        }
    }

    private String maneuverArrow(String type, String modifier) {
        if ("arrive".equals(type)) return "★";
        if ("roundabout".equals(type) || "rotary".equals(type)) return "↻";
        if (modifier.contains("uturn")) return "↶";
        if (modifier.contains("left")) return "↰";
        if (modifier.contains("right")) return "↱";
        return "↑";
    }

    private String maneuverLabel(String type, String modifier) {
        if ("arrive".equals(type)) return "Arrive";
        if ("roundabout".equals(type) || "rotary".equals(type)) return "Roundabout";
        if (modifier.contains("uturn")) return "U-turn";
        if (modifier.contains("slight left")) return "Keep L";
        if (modifier.contains("slight right")) return "Keep R";
        if (modifier.contains("left")) return "Left";
        if (modifier.contains("right")) return "Right";
        return "Straight";
    }

    private String shortName(String s) {
        if (s == null || s.isEmpty()) return "Dest";
        return s.length() > 14 ? s.substring(0, 14) + "…" : s;
    }



    // ------------------------------------------------------------------
    // OBD Polling + 2-Stage Bluetooth Stall / Auto-Reconnect Watchdog
    // ------------------------------------------------------------------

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

    private void runConnectionWatchdog(long nowMs, ElmProt.STAT st) {
		// In Demo Mode (used on Android Emulator), do not trigger Bluetooth reconnect
        if (CommService.medium == CommService.MEDIUM.DEMO) {
            state.connected = true;
            state.elmStatus = "DEMO";
            return;
        }
        boolean linkDown = (st == ElmProt.STAT.DISCONNECTED
                || st == ElmProt.STAT.ERROR
                || st == ElmProt.STAT.BUSERROR
                || st == ElmProt.STAT.STOPPED
                || st == ElmProt.STAT.UNDEFINED);
        long silentMs = (lastPacketMs > 0L) ? (nowMs - lastPacketMs) : 0L;

        if (linkDown || silentMs >= STALE_BT_RECONNECT_MS) {
            state.connected = false;
            state.elmStatus = "RECONNECTING";
            if (nowMs - lastReconnectTriggerMs >= RECONNECT_COOLDOWN_MS) {
                lastReconnectTriggerMs = nowMs;
                fixedPidsApplied = false;
                MainActivity.requestBluetoothReconnect();
            }
            return;
        }

        if (silentMs >= STALE_SOFT_RESET_MS && (nowMs - lastSoftKickMs >= STALE_SOFT_RESET_MS)) {
            lastSoftKickMs = nowMs;
            state.elmStatus = "STALLED";
            try {
                ObdProt.resetFixedPid();
                fixedPidsApplied = false;
                if (CommService.elm != null) {
                    CommService.elm.setService(ObdProt.OBD_SVC_NONE, false);
                    CommService.elm.setService(ObdProt.OBD_SVC_DATA, false);
                }
            } catch (Throwable ignored) {}
        }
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
            long nowMs = System.currentTimeMillis();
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

            runConnectionWatchdog(nowMs, st);

            boolean dataFresh = (nowMs - lastPacketMs) < STALE_SOFT_RESET_MS;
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

            if (dataFresh && lastSampleMs > 0L) {
                long dtMs = nowMs - lastSampleMs;
                if (dtMs > 0L && dtMs <= MAX_GAP_MS) {
                    double dtH = dtMs / 3_600_000.0;
                    double dKm = Math.max(0.0, state.speedKmh) * dtH;
                    state.tripAKm += dKm;
                    state.odometerKm += dKm;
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
                persistState();
            }

            if (alertMonitor != null) {
                DrivingAlertMonitor.AlertState alert = alertMonitor.checkAndBeep(nowMs, state.speedKmh, state.rpm);
                state.speedWarningActive = alert.speedExceeded;
                state.rpmWarningActive = alert.rpmExceeded;
                syncAlertConfigToState();
            }
			if (mapView != null && followCarMode) {
             mapView.updateNavigationDynamics(getEffectiveSpeedKmh(), getNextTurnDistanceM());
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

    private void loadPersistedState() {
        state.isCngMode = prefs.getBoolean(KEY_CNG_MODE, false);
        state.odometerKm = prefs.getFloat(KEY_ODO_KM, 0f);
        state.tripAKm = prefs.getFloat(KEY_TRIP_A_KM, 0f);
        petrolDistKm = prefs.getFloat(KEY_PETROL_DIST, 0f);
        petrolUsedL = prefs.getFloat(KEY_PETROL_USED, 0f);
        cngDistKm = prefs.getFloat(KEY_CNG_DIST, 0f);
        cngUsedKg = prefs.getFloat(KEY_CNG_USED, 0f);
        destName = prefs.getString(KEY_DEST_NAME, "");
        if (prefs.contains(KEY_DEST_LAT) && prefs.contains(KEY_DEST_LON)) {
            destLat = Double.longBitsToDouble(prefs.getLong(KEY_DEST_LAT, 0L));
            destLon = Double.longBitsToDouble(prefs.getLong(KEY_DEST_LON, 0L));
        }
    }

    private void persistState() {
        SharedPreferences.Editor ed = prefs.edit()
                .putBoolean(KEY_CNG_MODE, state.isCngMode)
                .putFloat(KEY_ODO_KM, (float) state.odometerKm)
                .putFloat(KEY_TRIP_A_KM, (float) state.tripAKm)
                .putFloat(KEY_PETROL_DIST, (float) petrolDistKm)
                .putFloat(KEY_PETROL_USED, (float) petrolUsedL)
                .putFloat(KEY_CNG_DIST, (float) cngDistKm)
                .putFloat(KEY_CNG_USED, (float) cngUsedKg)
                .putString(KEY_DEST_NAME, destName);
        if (!Double.isNaN(destLat) && !Double.isNaN(destLon)) {
            ed.putLong(KEY_DEST_LAT, Double.doubleToRawLongBits(destLat))
              .putLong(KEY_DEST_LON, Double.doubleToRawLongBits(destLon));
        } else {
            ed.remove(KEY_DEST_LAT).remove(KEY_DEST_LON);
        }
        ed.apply();
    }

    // ------------------------------------------------------------------
    // Interactive Cluster Callbacks
    // ------------------------------------------------------------------

    @Override
    public void onFuelModeSelected(boolean isCng) {
        state.isCngMode = isCng;
        persistState();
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
                    persistState();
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
                        persistState();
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
        if (mapContainer != null) {
            mapContainer.setVisibility(state.rightDialTelemetryMode ? View.GONE : View.VISIBLE);
        }
        clusterView.updateData(state);
    }

    @Override
    public void onObdPillClicked() {
        Toast.makeText(this, "Reconnecting ELM327 Bluetooth...", Toast.LENGTH_SHORT).show();
        fixedPidsApplied = false;
        lastReconnectTriggerMs = System.currentTimeMillis();
        MainActivity.requestBluetoothReconnect();
    }
}