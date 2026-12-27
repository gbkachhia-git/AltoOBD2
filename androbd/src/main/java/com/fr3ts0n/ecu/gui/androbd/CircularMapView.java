package com.fr3ts0n.ecu.gui.androbd;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native Android Canvas circular slippy-map view with 3-provider road tile fallback
 * (Esri World Street Map -> CartoDB Voyager -> OpenStreetMap), disk + memory caching,
 * road route polyline, destination pin, and rotating GPS arrow.
 */
public class CircularMapView extends View {

    private static final int TILE_SIZE = 256;
    private static final int MIN_ZOOM = 5;
    private static final int MAX_ZOOM = 18;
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
    private final Paint pAttr = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path clipPath = new Path();
    private final Path routePath = new Path();
    private final Path arrowPath = new Path();

    private final ExecutorService tileExecutor = Executors.newFixedThreadPool(4);
    private final Set<String> inFlight = Collections.synchronizedSet(new HashSet<String>());
    private final LruCache<String, Bitmap> memCache = new LruCache<>(64);
    private File diskCacheDir;

    private volatile int tilesLoadedCount = 0;
    private volatile String lastTileError = null;

    // Camera center (default Ahmedabad)
    private double centerLat = 23.0225;
    private double centerLon = 72.5714;
    private int zoom = 15;

    // Live vehicle & destination state
    private double carLat = Double.NaN;
    private double carLon = Double.NaN;
    private float carBearing = 0f;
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
        pHalo.setStrokeWidth(12f);
        pHalo.setStrokeCap(Paint.Cap.ROUND);
        pHalo.setStrokeJoin(Paint.Join.ROUND);

        pRoute.setColor(0xFF0284C7);
        pRoute.setStyle(Paint.Style.STROKE);
        pRoute.setStrokeWidth(7f);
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

        pAttr.setColor(0xBB334155);
        pAttr.setTextSize(15f);
        pAttr.setTextAlign(Paint.Align.CENTER);
    }

    public boolean hasRoadRoute() {
        return routePoints.size() >= 2;
    }

    public void setCarLocation(double lat, double lon, float bearing, boolean followCar) {
        this.carLat = lat;
        this.carLon = lon;
        this.carBearing = bearing;
        if (followCar) {
            this.centerLat = lat;
            this.centerLon = lon;
        }
        invalidate();
    }

    public void setDestination(double lat, double lon, boolean focusNow) {
        this.destLat = lat;
        this.destLon = lon;
        if (focusNow) {
            this.centerLat = lat;
            this.centerLon = lon;
            this.zoom = 14;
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
            invalidate();
        }
    }

    public void clearRoute() {
        destLat = Double.NaN;
        destLon = Double.NaN;
        routePoints.clear();
        pendingFitOnLayout = false;
        if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
            centerLat = carLat;
            centerLon = carLon;
            zoom = 15;
        }
        invalidate();
    }

    public void centerOnCar(int targetZoom) {
        if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
            centerLat = carLat;
            centerLon = carLon;
            zoom = clampZoom(targetZoom);
            invalidate();
        }
    }

    public void zoomIn() {
        zoom = clampZoom(zoom + 1);
        invalidate();
    }

    public void zoomOut() {
        zoom = clampZoom(zoom - 1);
        invalidate();
    }

    public void fitRouteBounds() {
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
            zoom = 15;
            invalidate();
            return;
        }

        float usableDiameter = Math.min(w, h) * 0.62f;
        int bestZoom = MIN_ZOOM;
        for (int z = MAX_ZOOM; z >= MIN_ZOOM; z--) {
            double x1 = lonToWorldX(minLon, z);
            double x2 = lonToWorldX(maxLon, z);
            double y1 = latToWorldY(maxLat, z);
            double y2 = latToWorldY(minLat, z);
            if (Math.abs(x2 - x1) <= usableDiameter && Math.abs(y2 - y1) <= usableDiameter) {
                bestZoom = z;
                break;
            }
        }
        zoom = bestZoom;
        invalidate();
    }

    public void shutdown() {
        tileExecutor.shutdownNow();
        memCache.evictAll();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (pendingFitOnLayout && w > 0 && h > 0) {
            fitRouteBounds();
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
                }
                if (isDragging) {
                    double cxWorld = lonToWorldX(centerLon, zoom) - dx;
                    double cyWorld = latToWorldY(centerLat, zoom) - dy;
                    centerLon = worldXToLon(cxWorld, zoom);
                    centerLat = worldYToLat(cyWorld, zoom);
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

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float radius = Math.min(w, h) * 0.5f;

        canvas.save();
        clipPath.reset();
        clipPath.addCircle(cx, cy, radius, Path.Direction.CW);
        canvas.clipPath(clipPath);

        // 1. Background & road map tiles
        canvas.drawRect(0, 0, w, h, pBg);
        drawTiles(canvas, w, h, cx, cy);

        // 2. Actual road route polyline (blue) or dashed fallback only if offline
        drawRoute(canvas, cx, cy);

        // 3. Destination pin
        if (!Double.isNaN(destLat) && !Double.isNaN(destLon)) {
            float dx = (float) (lonToWorldX(destLon, zoom) - lonToWorldX(centerLon, zoom) + cx);
            float dy = (float) (latToWorldY(destLat, zoom) - latToWorldY(centerLat, zoom) + cy);
            canvas.drawCircle(dx, dy, 13f, pPinStroke);
            canvas.drawCircle(dx, dy, 10f, pPinFill);
        }

        // 4. Live rotating car arrow
        if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
            float vx = (float) (lonToWorldX(carLon, zoom) - lonToWorldX(centerLon, zoom) + cx);
            float vy = (float) (latToWorldY(carLat, zoom) - latToWorldY(centerLat, zoom) + cy);
            drawCarArrow(canvas, vx, vy, carBearing);
        }

        // 5. Attribution or tile diagnostic if 0 tiles loaded
        String footer = (tilesLoadedCount == 0 && lastTileError != null)
                ? ("Map err: " + lastTileError)
                : "© Esri / OpenStreetMap";
        canvas.drawText(footer, cx, h - 4f, pAttr);

        canvas.restore();
    }

    private void drawTiles(Canvas canvas, int w, int h, float cx, float cy) {
        double centerWorldX = lonToWorldX(centerLon, zoom);
        double centerWorldY = latToWorldY(centerLat, zoom);

        double leftWorldX = centerWorldX - cx;
        double topWorldY = centerWorldY - cy;
        double rightWorldX = centerWorldX + cx;
        double bottomWorldY = centerWorldY + cy;

        int maxTile = (1 << zoom) - 1;
        int startTileX = (int) Math.floor(leftWorldX / TILE_SIZE);
        int endTileX = (int) Math.floor(rightWorldX / TILE_SIZE);
        int startTileY = Math.max(0, (int) Math.floor(topWorldY / TILE_SIZE));
        int endTileY = Math.min(maxTile, (int) Math.floor(bottomWorldY / TILE_SIZE));

        for (int tx = startTileX; tx <= endTileX; tx++) {
            int wrappedX = ((tx % (maxTile + 1)) + (maxTile + 1)) % (maxTile + 1);
            for (int ty = startTileY; ty <= endTileY; ty++) {
                float drawX = (float) (tx * TILE_SIZE - centerWorldX + cx);
                float drawY = (float) (ty * TILE_SIZE - centerWorldY + cy);

                String key = zoom + "_" + wrappedX + "_" + ty;
                Bitmap bmp = memCache.get(key);
                if (bmp != null && !bmp.isRecycled()) {
                    canvas.drawBitmap(bmp, drawX, drawY, pTile);
                } else {
                    canvas.drawRect(drawX, drawY, drawX + TILE_SIZE, drawY + TILE_SIZE, pGrid);
                    requestTileAsync(zoom, wrappedX, ty, key);
                }
            }
        }
    }

    private void drawRoute(Canvas canvas, float cx, float cy) {
        double centerWorldX = lonToWorldX(centerLon, zoom);
        double centerWorldY = latToWorldY(centerLat, zoom);

        if (routePoints.size() >= 2) {
            routePath.reset();
            for (int i = 0; i < routePoints.size(); i++) {
                double[] pt = routePoints.get(i);
                float sx = (float) (lonToWorldX(pt[1], zoom) - centerWorldX + cx);
                float sy = (float) (latToWorldY(pt[0], zoom) - centerWorldY + cy);
                if (i == 0) routePath.moveTo(sx, sy);
                else routePath.lineTo(sx, sy);
            }
            canvas.drawPath(routePath, pHalo);
            canvas.drawPath(routePath, pRoute);
        } else if (!Double.isNaN(carLat) && !Double.isNaN(destLat)) {
            float sx1 = (float) (lonToWorldX(carLon, zoom) - centerWorldX + cx);
            float sy1 = (float) (latToWorldY(carLat, zoom) - centerWorldY + cy);
            float sx2 = (float) (lonToWorldX(destLon, zoom) - centerWorldX + cx);
            float sy2 = (float) (latToWorldY(destLat, zoom) - centerWorldY + cy);
            canvas.drawLine(sx1, sy1, sx2, sy2, pFallback);
        }
    }

    private void drawCarArrow(Canvas canvas, float x, float y, float bearingDeg) {
        canvas.save();
        canvas.translate(x, y);
        canvas.rotate(bearingDeg);
        arrowPath.reset();
        arrowPath.moveTo(0f, -20f);
        arrowPath.lineTo(14f, 15f);
        arrowPath.lineTo(0f, 7f);
        arrowPath.lineTo(-14f, 15f);
        arrowPath.close();
        canvas.drawPath(arrowPath, pArrowFill);
        canvas.drawPath(arrowPath, pArrowStroke);
        canvas.restore();
    }

    private void requestTileAsync(final int z, final int x, final int y, final String key) {
        if (tileExecutor.isShutdown() || !inFlight.add(key)) return;

        tileExecutor.execute(() -> {
            try {
                File cachedFile = new File(diskCacheDir, key + ".img");
                if (cachedFile.exists() && cachedFile.length() > 100) {
                    Bitmap diskBmp = BitmapFactory.decodeFile(cachedFile.getAbsolutePath());
                    if (diskBmp != null) {
                        memCache.put(key, diskBmp);
                        tilesLoadedCount++;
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
                    lastTileError = err;
                    postInvalidate();
                }
            } finally {
                inFlight.remove(key);
            }
        });
    }

    private int clampZoom(int z) {
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, z));
    }

    private double lonToWorldX(double lon, int z) {
        double scale = TILE_SIZE * (1 << z);
        return ((lon + 180.0) / 360.0) * scale;
    }

    private double latToWorldY(double lat, int z) {
        double clamped = Math.max(-85.05112878, Math.min(85.05112878, lat));
        double rad = Math.toRadians(clamped);
        double scale = TILE_SIZE * (1 << z);
        return (1.0 - Math.log(Math.tan(rad) + (1.0 / Math.cos(rad))) / Math.PI) * 0.5 * scale;
    }

    private double worldXToLon(double x, int z) {
        double scale = TILE_SIZE * (1 << z);
        double lon = (x / scale) * 360.0 - 180.0;
        while (lon > 180.0) lon -= 360.0;
        while (lon < -180.0) lon += 360.0;
        return lon;
    }

    private double worldYToLat(double y, int z) {
        double scale = TILE_SIZE * (1 << z);
        double n = Math.PI - (2.0 * Math.PI * y) / scale;
        return Math.toDegrees(Math.atan(Math.sinh(n)));
    }
}