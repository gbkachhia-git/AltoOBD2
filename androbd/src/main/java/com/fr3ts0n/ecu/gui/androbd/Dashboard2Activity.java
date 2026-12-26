package com.fr3ts0n.ecu.gui.androbd;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Outline;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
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
 * with live GPS OpenStreetMap navigation, destination routing,
 * and automatic Bluetooth stall/disconnect watchdog recovery.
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

    // Strictly sorted ascending for ObdProt.setFixedPid binarySearch
    private static final int[] DASH2_PIDS = {
        0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x42, 0x5E
    };

    private SharedPreferences prefs;
    private Dashboard2ClusterView clusterView;
    private FrameLayout mapContainer;
    private WebView mapWebView;
    private TextView tvMapBanner;

    private final Dashboard2ClusterView.ClusterData state = new Dashboard2ClusterView.ClusterData();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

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

    // Live GPS & Destination state
    private LocationManager locationManager;
    private boolean mapPageReady = false;
    private double currLat = Double.NaN;
    private double currLon = Double.NaN;
    private float currBearing = 0f;
    private String destName = "";
    private double destLat = Double.NaN;
    private double destLon = Double.NaN;
    private long lastRouteFetchMs = 0L;
    private double lastRouteDistKm = Double.NaN;
    private double lastRouteEtaMin = Double.NaN;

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
        loadPersistedState();

        clusterView = findViewById(R.id.dashboard2_cluster);
        mapContainer = findViewById(R.id.right_map_container);
        mapWebView = findViewById(R.id.right_map_webview);
        tvMapBanner = findViewById(R.id.tv_map_banner);

        clusterView.setInteractionListener(this);
        clusterView.updateData(state);

        findViewById(R.id.btn_set_dest).setOnClickListener(v -> showDestinationDialog());
        findViewById(R.id.btn_toggle_ecu).setOnClickListener(v -> onRightDialClicked());
        tvMapBanner.setOnClickListener(v -> showDestinationDialog());

        setupCircularMapWebView();
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupCircularMapWebView() {
        WebSettings ws = mapWebView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setGeolocationEnabled(true);
        mapWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                mapPageReady = true;
                pushLocationAndDestToMap();
                if (!Double.isNaN(currLat) && !Double.isNaN(destLat)) {
                    fetchDrivingRouteAsync();
                }
            }
        });
        mapWebView.loadDataWithBaseURL("https://tile.openstreetmap.org/", buildLeafletHtml(),
                "text/html", "UTF-8", null);
    }

    private String buildLeafletHtml() {
        return "<!DOCTYPE html><html><head>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'/>"
                + "<link rel='stylesheet' href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'/>"
                + "<script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script>"
                + "<style>html,body,#map{margin:0;padding:0;width:100%;height:100%;background:#e5e9ef;}"
                + ".leaflet-control-attribution,.leaflet-control-zoom{display:none!important;}"
                + ".car-arrow{width:0;height:0;border-left:9px solid transparent;border-right:9px solid transparent;"
                + "border-bottom:22px solid #dc2626;filter:drop-shadow(0 0 3px #fff);transform-origin:center;}"
                + "</style></head><body><div id='map'></div><script>"
                + "var map=L.map('map',{zoomControl:false,attributionControl:false}).setView([23.0225,72.5714],15);"
                + "L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19}).addTo(map);"
                + "var carMarker=null, destMarker=null, routeLine=null;"
                + "function updateCar(lat,lon,bearing){"
                + "  var icon=L.divIcon({className:'',html:\"<div class='car-arrow' style='transform:rotate(\"+bearing+\"deg)'></div>\",iconSize:[18,22],iconAnchor:[9,11]});"
                + "  if(!carMarker){carMarker=L.marker([lat,lon],{icon:icon}).addTo(map);}else{carMarker.setLatLng([lat,lon]);carMarker.setIcon(icon);}"
                + "  map.setView([lat,lon], Math.max(map.getZoom(),15), {animate:true});"
                + "}"
                + "function setDest(lat,lon,name){"
                + "  if(destMarker){map.removeLayer(destMarker);}"
                + "  destMarker=L.circleMarker([lat,lon],{radius:8,color:'#0284c7',fillColor:'#38d4f5',fillOpacity:0.95}).addTo(map);"
                + "}"
                + "function setRoute(coordsJson){"
                + "  if(routeLine){map.removeLayer(routeLine);}"
                + "  var pts=JSON.parse(coordsJson);"
                + "  if(pts && pts.length>1){routeLine=L.polyline(pts,{color:'#0284c7',weight:5,opacity:0.9}).addTo(map);}"
                + "}"
                + "function clearRoute(){"
                + "  if(destMarker){map.removeLayer(destMarker);destMarker=null;}"
                + "  if(routeLine){map.removeLayer(routeLine);routeLine=null;}"
                + "}"
                + "</script></body></html>";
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
        ioExecutor.shutdownNow();
        if (mapWebView != null) {
            mapWebView.destroy();
        }
    }

    // ------------------------------------------------------------------
    // Live GPS Location & Destination Routing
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
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 3f, this);
                Location last = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (last != null) onLocationChanged(last);
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 10f, this);
                if (Double.isNaN(currLat)) {
                    Location lastNet = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                    if (lastNet != null) onLocationChanged(lastNet);
                }
            }
        } catch (SecurityException ignored) {}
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
        currLat = loc.getLatitude();
        currLon = loc.getLongitude();
        if (loc.hasBearing()) currBearing = loc.getBearing();
        pushLocationAndDestToMap();
        updateMapBannerText();
        if (!Double.isNaN(destLat) && (System.currentTimeMillis() - lastRouteFetchMs > 25_000L)) {
            fetchDrivingRouteAsync();
        }
    }

    @Override public void onProviderEnabled(@NonNull String provider) { startLocationUpdates(); }
    @Override public void onProviderDisabled(@NonNull String provider) {}
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

    private void pushLocationAndDestToMap() {
        if (!mapPageReady || mapWebView == null) return;
        if (!Double.isNaN(currLat) && !Double.isNaN(currLon)) {
            String js = String.format(Locale.US, "updateCar(%.6f,%.6f,%.1f);", currLat, currLon, currBearing);
            mapWebView.evaluateJavascript(js, null);
        }
        if (!Double.isNaN(destLat) && !Double.isNaN(destLon)) {
            String safeName = destName.replace("'", "");
            String js = String.format(Locale.US, "setDest(%.6f,%.6f,'%s');", destLat, destLon, safeName);
            mapWebView.evaluateJavascript(js, null);
        }
    }

    private void updateMapBannerText() {
        if (tvMapBanner == null) return;
        if (!Double.isNaN(destLat) && !Double.isNaN(currLat)) {
            if (!Double.isNaN(lastRouteDistKm) && !Double.isNaN(lastRouteEtaMin)) {
                tvMapBanner.setText(String.format(Locale.US, "%s • %.1f km (%.0f min)",
                        shortName(destName), lastRouteDistKm, lastRouteEtaMin));
            } else {
                float[] res = new float[1];
                Location.distanceBetween(currLat, currLon, destLat, destLon, res);
                tvMapBanner.setText(String.format(Locale.US, "%s • %.1f km",
                        shortName(destName), res[0] / 1000.0));
            }
        } else if (!Double.isNaN(currLat)) {
            tvMapBanner.setText(String.format(Locale.US, "GPS %.4f, %.4f", currLat, currLon));
        } else {
            tvMapBanner.setText("GPS: Acquiring fix...");
        }
    }

    private String shortName(String s) {
        if (s == null || s.isEmpty()) return "Dest";
        return s.length() > 14 ? s.substring(0, 14) + "…" : s;
    }

    private void showDestinationDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(40, 20, 40, 10);

        final EditText etDest = new EditText(this);
        etDest.setHint("Enter destination (e.g., SG Highway, Ahmedabad)");
        etDest.setSingleLine(true);
        if (!destName.isEmpty()) etDest.setText(destName);
        box.addView(etDest);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Navigate to Destination")
                .setView(box)
                .setPositiveButton("Set Route", (d, w) -> {
                    String query = etDest.getText().toString().trim();
                    if (!query.isEmpty()) {
                        geocodeAndRouteAsync(query);
                    }
                })
                .setNegativeButton("Cancel", null);

        if (!Double.isNaN(destLat)) {
            b.setNeutralButton("Clear / Google Maps", (d, w) -> showDestinationOptions());
        }
        b.show();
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
                persistState();
                if (mapPageReady) mapWebView.evaluateJavascript("clearRoute();", null);
                updateMapBannerText();
            }
        }).show();
    }

    private void geocodeAndRouteAsync(final String query) {
        tvMapBanner.setText("Searching: " + shortName(query));
        ioExecutor.execute(() -> {
            double foundLat = Double.NaN;
            double foundLon = Double.NaN;
            try {
                if (Geocoder.isPresent()) {
                    Geocoder geo = new Geocoder(this, Locale.getDefault());
                    List<Address> list = geo.getFromLocationName(query, 1);
                    if (list != null && !list.isEmpty()) {
                        foundLat = list.get(0).getLatitude();
                        foundLon = list.get(0).getLongitude();
                    }
                }
                if (Double.isNaN(foundLat)) {
                    String urlStr = "https://nominatim.openstreetmap.org/search?format=json&limit=1&q="
                            + URLEncoder.encode(query, "UTF-8");
                    JSONArray arr = new JSONArray(httpGet(urlStr));
                    if (arr.length() > 0) {
                        JSONObject first = arr.getJSONObject(0);
                        foundLat = first.getDouble("lat");
                        foundLon = first.getDouble("lon");
                    }
                }
            } catch (Exception ignored) {}

            final double fLat = foundLat;
            final double fLon = foundLon;
            uiHandler.post(() -> {
                if (Double.isNaN(fLat)) {
                    Toast.makeText(this, "Destination not found: " + query, Toast.LENGTH_LONG).show();
                    updateMapBannerText();
                    return;
                }
                destName = query;
                destLat = fLat;
                destLon = fLon;
                lastRouteFetchMs = 0L;
                persistState();
                pushLocationAndDestToMap();
                updateMapBannerText();
                fetchDrivingRouteAsync();
            });
        });
    }

    private void fetchDrivingRouteAsync() {
        if (Double.isNaN(currLat) || Double.isNaN(destLat)) return;
        lastRouteFetchMs = System.currentTimeMillis();
        final double sLat = currLat, sLon = currLon, dLat = destLat, dLon = destLon;

        ioExecutor.execute(() -> {
            try {
                String urlStr = String.format(Locale.US,
                        "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson",
                        sLon, sLat, dLon, dLat);
                JSONObject root = new JSONObject(httpGet(urlStr));
                JSONArray routes = root.optJSONArray("routes");
                if (routes == null || routes.length() == 0) return;
                JSONObject route = routes.getJSONObject(0);
                final double distKm = route.getDouble("distance") / 1000.0;
                final double etaMin = route.getDouble("duration") / 60.0;
                JSONArray coords = route.getJSONObject("geometry").getJSONArray("coordinates");

                JSONArray leafletPts = new JSONArray();
                for (int i = 0; i < coords.length(); i++) {
                    JSONArray c = coords.getJSONArray(i);
                    JSONArray pt = new JSONArray();
                    pt.put(c.getDouble(1)); // lat
                    pt.put(c.getDouble(0)); // lon
                    leafletPts.put(pt);
                }
                final String coordsJson = leafletPts.toString();

                uiHandler.post(() -> {
                    lastRouteDistKm = distKm;
                    lastRouteEtaMin = etaMin;
                    updateMapBannerText();
                    if (mapPageReady && mapWebView != null) {
                        mapWebView.evaluateJavascript("setRoute('" + coordsJson + "');", null);
                    }
                });
            } catch (Exception ignored) {}
        });
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(6000);
        conn.setRequestProperty("User-Agent", "AltoOBD2-Android/1.0");
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return sb.toString();
        } finally {
            conn.disconnect();
        }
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
        boolean linkDown = (st == ElmProt.STAT.DISCONNECTED
                || st == ElmProt.STAT.ERROR
                || st == ElmProt.STAT.BUSERROR
                || st == ElmProt.STAT.STOPPED
                || st == ElmProt.STAT.UNDEFINED);
        long silentMs = (lastPacketMs > 0L) ? (nowMs - lastPacketMs) : 0L;

        // Stage 2: Link dropped or silent > 14s -> full Bluetooth reconnect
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

        // Stage 1: Socket open but frozen > 6s -> kick ELM327 PID loop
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

            // Only accumulate trip distance & fuel while OBD packets are actively arriving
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