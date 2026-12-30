package com.fr3ts0n.ecu.gui.androbd;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native Android Canvas circular navigation map featuring:
 *  - Heading-Up (Course-Up) smooth map rotation so the car arrow always points vertically UP
 *  - Speed-adaptive smooth fractional auto-zoom guaranteeing minimum visible road ahead
 *  - Turn-aware zoom-in when approaching intersections
 *  - 3-provider road tile fallback (Esri World Street Map -> CartoDB Voyager -> OpenStreetMap)
 */
public class CircularMapView extends View {

    private static final int TILE_SIZE = 256;
    private static final int MIN_TILE_ZOOM = 5;
    private static final int MAX_TILE_ZOOM = 18;
    private static final float MIN_AUTO_ZOOM = 13.0f;
    private static final float MAX_AUTO_ZOOM = 17.5f;
    private static final long FAILED_TILE_RETRY_MS = 6000L;
    private static final String TILE_USER_AGENT = "AltoOBD2-Android/1.0 (Android)";

    private final Paint pBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGrid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTile = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint pHalo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pRoute = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFallback = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pPinFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pPinStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pArrowFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pArrowStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pCompassBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pCompassText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pAttr = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path clipPath = new Path();
    private final Path routePath = new Path();
    private final Path arrowPath = new Path();

    private final ExecutorService tileExecutor = Executors.newFixedThreadPool(4);
    private final Set<String> inFlight = Collections.synchronizedSet(new HashSet<String>());
    private final Map<String, Long> failedTileTimes = Collections.synchronizedMap(new HashMap<String, Long>());
    private final LruCache<String, Bitmap> memCache = new LruCache<>(72);
    private File diskCacheDir;

    private volatile int tilesLoadedCount = 0;
    private volatile String lastTileError = null;

    // Camera center (default Ahmedabad)
    private double centerLat = 23.0225;
    private double centerLon = 72.5714;

    // Smooth fractional zoom & heading-up rotation state
    private float currentZoom = 16.5f;
    private float targetZoom = 16.5f;
    private float manualZoomOffset = 0f;
    private boolean headingUpMode = true;
    private boolean autoZoomEnabled = true;

    private float targetBearing = 0f;
    private float displayBearing = 0f;
    private float displayMapRotation = 0f; // smoothly eases to displayBearing in NAV mode, or 0 in FIT mode
    private long lastAnimFrameMs = 0L;

    // Speed & turn-aware look-ahead inputs
    private double currentSpeedKmh = 0.0;
    private double nextTurnDistM = Double.NaN;

    // Live vehicle & destination state
    private double carLat = Double.NaN;
    private double carLon = Double.NaN;
    private double destLat = Double.NaN;
    private double destLon = Double.NaN;

    private final List<double[]> routePoints = new ArrayList<>();
    private boolean pendingFitOnLayout = false;

    // Touch drag panning state
    private float lastTouchX = 0f;
    private float lastTouchY = 0f;
    private boolean isDragging = false;

    public CircularMapView(Context context) {
        super(context);
        init(context);
    }

    public CircularMapView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public CircularMapView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        diskCacheDir = new File(context.getCacheDir(), "road_map_tiles_v2");
        if (!diskCacheDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            diskCacheDir.mkdirs();
        }

        pBg.setColor(0xFFEAECEF);
        pBg.setStyle(Paint.Style.FILL);

        pGrid.setColor(0xFFD5DCE4);
        pGrid.setStyle(Paint.Style.STROKE);
        pGrid.setStrokeWidth(1.5f);

        pHalo.setColor(0xEEFFFFFF);
        pHalo.setStyle(Paint.Style.STROKE);
        pHalo.setStrokeWidth(13f);
        pHalo.setStrokeCap(Paint.Cap.ROUND);
        pHalo.setStrokeJoin(Paint.Join.ROUND);

        pRoute.setColor(0xFF0284C7);
        pRoute.setStyle(Paint.Style.STROKE);
        pRoute.setStrokeWidth(7.5f);
        pRoute.setStrokeCap(Paint.Cap.ROUND);
        pRoute.setStrokeJoin(Paint.Join.ROUND);

        pFallback.setColor(0xFFF59E0B);
        pFallback.setStyle(Paint.Style.STROKE);
        pFallback.setStrokeWidth(5f);
        pFallback.setStrokeCap(Paint.Cap.ROUND);
        pFallback.setPathEffect(new DashPathEffect(new float[]{14f, 10f}, 0f));

        pPinFill.setColor(0xFF0284C7);
        pPinFill.setStyle(Paint.Style.FILL);

        pPinStroke.setColor(0xFFFFFFFF);
        pPinStroke.setStyle(Paint.Style.STROKE);
        pPinStroke.setStrokeWidth(4f);

        pArrowFill.setColor(0xFFDC2626);
        pArrowFill.setStyle(Paint.Style.FILL);

        pArrowStroke.setColor(0xFFFFFFFF);
        pArrowStroke.setStyle(Paint.Style.STROKE);
        pArrowStroke.setStrokeWidth(3f);

        pCompassBg.setColor(0xCC0F172A);
        pCompassBg.setStyle(Paint.Style.FILL);

        pCompassText.setColor(0xFFF87171);
        pCompassText.setTextSize(20f);
        pCompassText.setFakeBoldText(true);
        pCompassText.setTextAlign(Paint.Align.CENTER);

        pAttr.setColor(0xBB334155);
        pAttr.setTextSize(14f);
        pAttr.setTextAlign(Paint.Align.CENTER);
    }

    public boolean hasRoadRoute() {
        return routePoints.size() >= 2;
    }

    public boolean isHeadingUpMode() {
        return headingUpMode;
    }

    public void setCarLocation(double lat, double lon, float bearing, boolean followCar) {
        this.carLat = lat;
        this.carLon = lon;
        this.targetBearing = normalizeAngle(bearing);
        this.headingUpMode = followCar;
        if (followCar) {
            this.autoZoomEnabled = true;
            this.centerLat = lat;
            this.centerLon = lon;
            recomputeSpeedAutoZoom();
        }
        invalidate();
    }

    /**
     * Updates live car speed (km/h) and upcoming turn distance (meters) so the map
     * automatically adjusts zoom and guarantees sufficient minimum road visibility ahead.
     */
    public void updateNavigationDynamics(double speedKmh, double nextTurnDistanceM) {
        this.currentSpeedKmh = Math.max(0.0, speedKmh);
        this.nextTurnDistM = nextTurnDistanceM;
        if (headingUpMode && autoZoomEnabled) {
            recomputeSpeedAutoZoom();
            invalidate();
        }
    }

    public void setDestination(double lat, double lon, boolean focusNow) {
        this.destLat = lat;
        this.destLon = lon;
        if (focusNow) {
            this.headingUpMode = false;
            this.autoZoomEnabled = false;
            this.centerLat = lat;
            this.centerLon = lon;
            this.targetZoom = 14.5f;
            this.currentZoom = 14.5f;
        }
        invalidate();
    }

    public void setRoutePoints(List<double[]> points, boolean fitNow) {
        routePoints.clear();
        if (points != null) {
            routePoints.addAll(points);
        }
        if (fitNow) {
            fitRouteBounds();
        } else {
            if (headingUpMode && autoZoomEnabled) {
                recomputeSpeedAutoZoom();
            }
            invalidate();
        }
    }

    public void clearRoute() {
        destLat = Double.NaN;
        destLon = Double.NaN;
        nextTurnDistM = Double.NaN;
        routePoints.clear();
        pendingFitOnLayout = false;
        manualZoomOffset = 0f;
        headingUpMode = true;
        autoZoomEnabled = true;
        if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
            centerLat = carLat;
            centerLon = carLon;
            recomputeSpeedAutoZoom();
        }
        invalidate();
    }

    public void centerOnCar(int targetZoomHint) {
        headingUpMode = true;
        autoZoomEnabled = true;
        manualZoomOffset = 0f;
        if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
            centerLat = carLat;
            centerLon = carLon;
            recomputeSpeedAutoZoom();
        } else {
            targetZoom = clampFloatZoom(targetZoomHint);
        }
        invalidate();
    }

    public void zoomIn() {
        if (headingUpMode && autoZoomEnabled) {
            manualZoomOffset = Math.min(2.0f, manualZoomOffset + 0.5f);
            recomputeSpeedAutoZoom();
        } else {
            targetZoom = clampFloatZoom(targetZoom + 0.8f);
        }
        invalidate();
    }

    public void zoomOut() {
        if (headingUpMode && autoZoomEnabled) {
            manualZoomOffset = Math.max(-2.5f, manualZoomOffset - 0.5f);
            recomputeSpeedAutoZoom();
        } else {
            targetZoom = clampFloatZoom(targetZoom - 0.8f);
        }
        invalidate();
    }

    public void fitRouteBounds() {
        headingUpMode = false;
        autoZoomEnabled = false;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            pendingFitOnLayout = true;
            return;
        }
        pendingFitOnLayout = false;

        double minLat = Double.POSITIVE_INFINITY, maxLat = Double.NEGATIVE_INFINITY;
        double minLon = Double.POSITIVE_INFINITY, maxLon = Double.NEGATIVE_INFINITY;
        int count = 0;

        if (!routePoints.isEmpty()) {
            for (double[] pt : routePoints) {
                minLat = Math.min(minLat, pt[0]);
                maxLat = Math.max(maxLat, pt[0]);
                minLon = Math.min(minLon, pt[1]);
                maxLon = Math.max(maxLon, pt[1]);
                count++;
            }
        }
        if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
            minLat = Math.min(minLat, carLat);
            maxLat = Math.max(maxLat, carLat);
            minLon = Math.min(minLon, carLon);
            maxLon = Math.max(maxLon, carLon);
            count++;
        }
        if (!Double.isNaN(destLat) && !Double.isNaN(destLon)) {
            minLat = Math.min(minLat, destLat);
            maxLat = Math.max(maxLat, destLat);
            minLon = Math.min(minLon, destLon);
            maxLon = Math.max(maxLon, destLon);
            count++;
        }
        if (count == 0) return;

        centerLat = (minLat + maxLat) * 0.5;
        centerLon = (minLon + maxLon) * 0.5;

        if (Math.abs(maxLat - minLat) < 1e-5 && Math.abs(maxLon - minLon) < 1e-5) {
            targetZoom = 15.5f;
            invalidate();
            return;
        }

        float usableDiameter = Math.min(w, h) * 0.62f;
        float bestZoom = MIN_TILE_ZOOM;
        for (float z = MAX_TILE_ZOOM; z >= MIN_TILE_ZOOM; z -= 0.25f) {
            double x1 = lonToWorldX(minLon, z);
            double x2 = lonToWorldX(maxLon, z);
            double y1 = latToWorldY(maxLat, z);
            double y2 = latToWorldY(minLat, z);
            if (Math.abs(x2 - x1) <= usableDiameter && Math.abs(y2 - y1) <= usableDiameter) {
                bestZoom = z;
                break;
            }
        }
        targetZoom = bestZoom;
        invalidate();
    }

    /**
     * Computes exact fractional target zoom from car speed and dial size so the driver
     * always sees at least the required minimum road distance ahead (180 m at crawl up to
     * ~1,350 m at highway speed), while smoothly zooming in when approaching a turn.
     */
    private void recomputeSpeedAutoZoom() {
        double s = Math.max(0.0, Math.min(130.0, currentSpeedKmh));
        double speedMs = s / 3.6;

        // Required minimum road visible ahead (meters):
        // 0 km/h -> 180 m, 30 km/h -> 350 m, 50 km/h -> 540 m, 70 km/h -> 770 m, 100 km/h -> 1190 m
        double minRoadAheadM = Math.max(180.0, 140.0 + (speedMs * 20.0) + (s * s * 0.05));

        // When nearing a turn (50 m .. 600 m), keep the turn visible while gently zooming closer
        if (!Double.isNaN(nextTurnDistM) && nextTurnDistM > 50.0 && nextTurnDistM < 600.0) {
            minRoadAheadM = Math.max(180.0, Math.min(minRoadAheadM, nextTurnDistM * 1.45));
        }

        int minDim = Math.min(getWidth(), getHeight());
        // With car arrow at cy + 0.24*R and top banner occupying ~0.26*R, usable ahead space is ~0.98*R (= 0.49*diameter)
        double aheadPx = (minDim > 40) ? (minDim * 0.49) : 260.0;
        double refLat = !Double.isNaN(carLat) ? carLat : centerLat;
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(refLat)));

        double requiredMpp = minRoadAheadM / Math.max(100.0, aheadPx);
        double exactZoom = Math.log((156543.03392 * cosLat) / requiredMpp) / Math.log(2.0);
        float clamped = (float) Math.max(MIN_AUTO_ZOOM, Math.min(MAX_AUTO_ZOOM, exactZoom));
        targetZoom = clampFloatZoom(clamped + manualZoomOffset);
    }

    public void shutdown() {
        tileExecutor.shutdownNow();
        memCache.evictAll();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            if (pendingFitOnLayout) {
                fitRouteBounds();
            } else if (headingUpMode && autoZoomEnabled) {
                recomputeSpeedAutoZoom();
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                isDragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getX() - lastTouchX;
                float dy = event.getY() - lastTouchY;
                if (!isDragging && (Math.abs(dx) > 6f || Math.abs(dy) > 6f)) {
                    isDragging = true;
                    // Pause heading-up lock while user drags manually; tap NAV to re-lock
                    headingUpMode = false;
                    autoZoomEnabled = false;
                }
                if (isDragging) {
                    // Convert screen drag delta back to North-Up world delta using active map rotation
                    double rad = Math.toRadians(displayMapRotation);
                    double cos = Math.cos(rad);
                    double sin = Math.sin(rad);
                    double worldDx = dx * cos - dy * sin;
                    double worldDy = dx * sin + dy * cos;

                    double cxWorld = lonToWorldX(centerLon, currentZoom) - worldDx;
                    double cyWorld = latToWorldY(centerLat, currentZoom) - worldDy;
                    centerLon = worldXToLon(cxWorld, currentZoom);
                    centerLat = worldYToLat(cyWorld, currentZoom);
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!isDragging) {
                    performClick();
                }
                isDragging = false;
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private boolean stepSmoothAnimations() {
        long now = SystemClock.uptimeMillis();
        float dtSec = (lastAnimFrameMs == 0L) ? 0.016f : Math.min(0.1f, (now - lastAnimFrameMs) / 1000f);
        lastAnimFrameMs = now;

        boolean animating = false;

        // 1. Smoothly ease vehicle bearing (shortest angular path across 359 -> 0)
        float bearingDiff = shortestAngleDelta(displayBearing, targetBearing);
        if (Math.abs(bearingDiff) > 0.25f) {
            float alpha = 1f - (float) Math.exp(-dtSec * 6.5);
            displayBearing = normalizeAngle(displayBearing + bearingDiff * alpha);
            animating = true;
        } else {
            displayBearing = targetBearing;
        }

        // 2. Smoothly ease map rotation: Heading-Up (= displayBearing) in NAV mode, North-Up (= 0) in FIT mode
        float desiredMapRot = headingUpMode ? displayBearing : 0f;
        float rotDiff = shortestAngleDelta(displayMapRotation, desiredMapRot);
        if (Math.abs(rotDiff) > 0.25f) {
            float alpha = 1f - (float) Math.exp(-dtSec * 6.5);
            displayMapRotation = normalizeAngle(displayMapRotation + rotDiff * alpha);
            animating = true;
        } else {
            displayMapRotation = desiredMapRot;
        }

        // 3. Smoothly ease fractional zoom based on speed / route bounds
        float zoomDiff = targetZoom - currentZoom;
        if (Math.abs(zoomDiff) > 0.008f) {
            float alpha = 1f - (float) Math.exp(-dtSec * 3.2);
            currentZoom += zoomDiff * alpha;
            animating = true;
        } else {
            currentZoom = targetZoom;
        }

        return animating;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        boolean needsMoreFrames = stepSmoothAnimations();

        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float radius = Math.min(w, h) * 0.5f;

        // In Heading-Up NAV mode, shift the car pivot downward so ~74% of the circle shows road AHEAD
        float pivotX = cx;
        float pivotY = headingUpMode ? (cy + radius * 0.24f) : cy;

        canvas.save();
        clipPath.reset();
        clipPath.addCircle(cx, cy, radius, Path.Direction.CW);
        canvas.clipPath(clipPath);

        // 1. Background
        canvas.drawRect(0, 0, w, h, pBg);

        // 2. Rotated map layer (road tiles + driving route + destination pin)
        // Rotating by -displayMapRotation keeps the car's forward heading straight UP (vertical)
        canvas.save();
        canvas.rotate(-displayMapRotation, pivotX, pivotY);

        drawTiles(canvas, w, h, pivotX, pivotY);
        drawRoute(canvas, pivotX, pivotY);

        if (!Double.isNaN(destLat) && !Double.isNaN(destLon)) {
            float dx = (float) (lonToWorldX(destLon, currentZoom) - lonToWorldX(centerLon, currentZoom) + pivotX);
            float dy = (float) (latToWorldY(destLat, currentZoom) - latToWorldY(centerLat, currentZoom) + pivotY);
            canvas.drawCircle(dx, dy, 13f, pPinStroke);
            canvas.drawCircle(dx, dy, 10f, pPinFill);
        }

        canvas.restore();

        // 3. Navigation car arrow
        if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
            if (headingUpMode) {
                // Locked strictly VERTICAL (0 deg = pointing straight UP) after left/right turns
                drawCarArrow(canvas, pivotX, pivotY, 0f);
            } else {
                // In FIT / overview mode, project car at its map position and rotate arrow relative to map
                double wx = lonToWorldX(carLon, currentZoom) - lonToWorldX(centerLon, currentZoom);
                double wy = latToWorldY(carLat, currentZoom) - latToWorldY(centerLat, currentZoom);
                double rad = Math.toRadians(-displayMapRotation);
                float sx = (float) (wx * Math.cos(rad) - wy * Math.sin(rad) + pivotX);
                float sy = (float) (wx * Math.sin(rad) + wy * Math.cos(rad) + pivotY);
                drawCarArrow(canvas, sx, sy, normalizeAngle(displayBearing - displayMapRotation));
            }
        }

        // 4. Compact North compass indicator on left edge when map is rotated
        if (Math.abs(shortestAngleDelta(0f, displayMapRotation)) > 3f) {
            drawNorthCompass(canvas, cx - radius * 0.78f, cy, -displayMapRotation);
        }

        // 5. Attribution or tile diagnostic if 0 tiles loaded
        String footer = (tilesLoadedCount == 0 && lastTileError != null)
                ? ("Map err: " + lastTileError)
                : "© Esri / OpenStreetMap";
        canvas.drawText(footer, cx, h - 4f, pAttr);

        canvas.restore();

        if (needsMoreFrames) {
            postInvalidateOnAnimation();
        }
    }

    private void drawNorthCompass(Canvas canvas, float x, float y, float northAngleDeg) {
        canvas.save();
        canvas.translate(x, y);
        canvas.drawCircle(0f, 0f, 18f, pCompassBg);
        canvas.rotate(northAngleDeg);
        canvas.drawText("N", 0f, 7f, pCompassText);
        canvas.restore();
    }

    private void drawTiles(Canvas canvas, int w, int h, float pivotX, float pivotY) {
        // Choose base integer tile zoom slightly biased downward so street labels remain crisp on HiDPI screens
        int tileZoom = clampTileZoom(Math.round(currentZoom - 0.30f));
        float tileScale = (float) Math.pow(2.0, currentZoom - tileZoom);

        double centerWorldX = lonToWorldX(centerLon, tileZoom);
        double centerWorldY = latToWorldY(centerLat, tileZoom);

        // Compute max radial screen distance from pivot so rotated corners never expose blank triangles
        float dxEdge = Math.max(pivotX, w - pivotX);
        float dyEdge = Math.max(pivotY, h - pivotY);
        double maxScreenRadius = Math.hypot(dxEdge, dyEdge) + 24.0;
        double worldRadius = maxScreenRadius / Math.max(0.25, tileScale);

        int maxTile = (1 << tileZoom) - 1;
        int startTileX = (int) Math.floor((centerWorldX - worldRadius) / TILE_SIZE);
        int endTileX = (int) Math.floor((centerWorldX + worldRadius) / TILE_SIZE);
        int startTileY = Math.max(0, (int) Math.floor((centerWorldY - worldRadius) / TILE_SIZE));
        int endTileY = Math.min(maxTile, (int) Math.floor((centerWorldY + worldRadius) / TILE_SIZE));

        canvas.save();
        canvas.scale(tileScale, tileScale, pivotX, pivotY);

        for (int tx = startTileX; tx <= endTileX; tx++) {
            int wrappedX = ((tx % (maxTile + 1)) + (maxTile + 1)) % (maxTile + 1);
            for (int ty = startTileY; ty <= endTileY; ty++) {
                float drawX = (float) (tx * TILE_SIZE - centerWorldX + pivotX);
                float drawY = (float) (ty * TILE_SIZE - centerWorldY + pivotY);

                String key = tileZoom + "_" + wrappedX + "_" + ty;
                Bitmap bmp = memCache.get(key);
                if (bmp != null && !bmp.isRecycled()) {
                    canvas.drawBitmap(bmp, drawX, drawY, pTile);
                } else {
                    canvas.drawRect(drawX, drawY, drawX + TILE_SIZE, drawY + TILE_SIZE, pGrid);
                    requestTileAsync(tileZoom, wrappedX, ty, key);
                }
            }
        }

        canvas.restore();
    }

    private void drawRoute(Canvas canvas, float pivotX, float pivotY) {
        double centerWorldX = lonToWorldX(centerLon, currentZoom);
        double centerWorldY = latToWorldY(centerLat, currentZoom);

        if (routePoints.size() >= 2) {
            routePath.reset();
            for (int i = 0; i < routePoints.size(); i++) {
                double[] pt = routePoints.get(i);
                float sx = (float) (lonToWorldX(pt[1], currentZoom) - centerWorldX + pivotX);
                float sy = (float) (latToWorldY(pt[0], currentZoom) - centerWorldY + pivotY);
                if (i == 0) routePath.moveTo(sx, sy);
                else routePath.lineTo(sx, sy);
            }
            canvas.drawPath(routePath, pHalo);
            canvas.drawPath(routePath, pRoute);
        } else if (!Double.isNaN(carLat) && !Double.isNaN(destLat)) {
            float sx1 = (float) (lonToWorldX(carLon, currentZoom) - centerWorldX + pivotX);
            float sy1 = (float) (latToWorldY(carLat, currentZoom) - centerWorldY + pivotY);
            float sx2 = (float) (lonToWorldX(destLon, currentZoom) - centerWorldX + pivotX);
            float sy2 = (float) (latToWorldY(destLat, currentZoom) - centerWorldY + pivotY);
            canvas.drawLine(sx1, sy1, sx2, sy2, pFallback);
        }
    }

    private void drawCarArrow(Canvas canvas, float x, float y, float bearingDeg) {
        canvas.save();
        canvas.translate(x, y);
        canvas.rotate(bearingDeg);
        arrowPath.reset();
        arrowPath.moveTo(0f, -22f);
        arrowPath.lineTo(15f, 16f);
        arrowPath.lineTo(0f, 8f);
        arrowPath.lineTo(-15f, 16f);
        arrowPath.close();
        canvas.drawPath(arrowPath, pArrowFill);
        canvas.drawPath(arrowPath, pArrowStroke);
        canvas.restore();
    }

    private void requestTileAsync(final int z, final int x, final int y, final String key) {
        if (tileExecutor.isShutdown()) return;
        Long lastFail = failedTileTimes.get(key);
        if (lastFail != null && (SystemClock.uptimeMillis() - lastFail) < FAILED_TILE_RETRY_MS) {
            return;
        }
        if (!inFlight.add(key)) return;

        tileExecutor.execute(() -> {
            try {
                File cachedFile = new File(diskCacheDir, key + ".img");
                if (cachedFile.exists() && cachedFile.length() > 100) {
                    Bitmap diskBmp = BitmapFactory.decodeFile(cachedFile.getAbsolutePath());
                    if (diskBmp != null) {
                        memCache.put(key, diskBmp);
                        tilesLoadedCount++;
                        failedTileTimes.remove(key);
                        postInvalidate();
                        return;
                    }
                }

                // 3-provider fallback: Esri World Street Map (z/y/x), Carto Voyager, OSM
                String[] urls = {
                    String.format(Locale.US,
                            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/%d/%d/%d",
                            z, y, x),
                    String.format(Locale.US,
                            "https://a.basemaps.cartocdn.com/rastertiles/voyager/%d/%d/%d.png",
                            z, x, y),
                    String.format(Locale.US,
                            "https://tile.openstreetmap.org/%d/%d/%d.png",
                            z, x, y)
                };

                String err = null;
                for (String urlStr : urls) {
                    HttpURLConnection conn = null;
                    try {
                        conn = (HttpURLConnection) new URL(urlStr).openConnection();
                        conn.setInstanceFollowRedirects(true);
                        conn.setConnectTimeout(8000);
                        conn.setReadTimeout(8000);
                        conn.setRequestProperty("User-Agent", TILE_USER_AGENT);
                        conn.setRequestProperty("Accept", "image/png,image/jpeg,image/*;q=0.8");

                        int code = conn.getResponseCode();
                        if (code >= 200 && code < 300) {
                            ByteArrayOutputStream baos = new ByteArrayOutputStream();
                            try (InputStream is = conn.getInputStream()) {
                                byte[] buf = new byte[4096];
                                int r;
                                while ((r = is.read(buf)) != -1) {
                                    baos.write(buf, 0, r);
                                }
                            }
                            byte[] bytes = baos.toByteArray();
                            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                            if (bmp != null) {
                                memCache.put(key, bmp);
                                tilesLoadedCount++;
                                lastTileError = null;
                                failedTileTimes.remove(key);
                                try (FileOutputStream fos = new FileOutputStream(cachedFile)) {
                                    fos.write(bytes);
                                } catch (Exception ignored) {}
                                postInvalidate();
                                return;
                            }
                            err = "DecodeFail";
                        } else {
                            err = "HTTP " + code;
                        }
                    } catch (Exception ex) {
                        err = ex.getClass().getSimpleName();
                    } finally {
                        if (conn != null) conn.disconnect();
                    }
                }
                if (err != null) {
                    failedTileTimes.put(key, SystemClock.uptimeMillis());
                    lastTileError = err;
                    postInvalidate();
                }
            } finally {
                inFlight.remove(key);
            }
        });
    }

    // ------------------------------------------------------------------
    // Projection & Angle Helpers
    // ------------------------------------------------------------------

    private int clampTileZoom(int z) {
        return Math.max(MIN_TILE_ZOOM, Math.min(MAX_TILE_ZOOM, z));
    }

    private float clampFloatZoom(float z) {
        return Math.max((float) MIN_TILE_ZOOM, Math.min((float) MAX_TILE_ZOOM, z));
    }

    private float normalizeAngle(float deg) {
        float a = deg % 360f;
        return (a < 0f) ? (a + 360f) : a;
    }

    private float shortestAngleDelta(float fromDeg, float toDeg) {
        float diff = (toDeg - fromDeg + 540f) % 360f - 180f;
        return (diff < -180f) ? (diff + 360f) : diff;
    }

    private double lonToWorldX(double lon, double z) {
        double scale = TILE_SIZE * Math.pow(2.0, z);
        return ((lon + 180.0) / 360.0) * scale;
    }

    private double latToWorldY(double lat, double z) {
        double clamped = Math.max(-85.05112878, Math.min(85.05112878, lat));
        double rad = Math.toRadians(clamped);
        double scale = TILE_SIZE * Math.pow(2.0, z);
        return (1.0 - Math.log(Math.tan(rad) + (1.0 / Math.cos(rad))) / Math.PI) * 0.5 * scale;
    }

    private double worldXToLon(double x, double z) {
        double scale = TILE_SIZE * Math.pow(2.0, z);
        double lon = (x / scale) * 360.0 - 180.0;
        while (lon > 180.0) lon -= 360.0;
        while (lon < -180.0) lon += 360.0;
        return lon;
    }

    private double worldYToLat(double y, double z) {
        double scale = TILE_SIZE * Math.pow(2.0, z);
        double n = Math.PI - (2.0 * Math.PI * y) / scale;
        return Math.toDegrees(Math.atan(Math.sinh(n)));
    }
}