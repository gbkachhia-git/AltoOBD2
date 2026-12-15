package com.fr3ts0n.ecu.gui.androbd;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Custom 3-dial brushed-metallic landscape instrument cluster ("Dashboard 2")
 * for Maruti Suzuki Alto 800 (3-Cylinder 796cc F8D) with Petrol & CNG.
 */
public class Dashboard2ClusterView extends View {

    public interface InteractionListener {
        void onFuelModeSelected(boolean isCng);
        void onTripPodClicked();
        void onOdometerClicked();
        void onRightDialClicked();
    }

    public static class ClusterData {
        public boolean connected = false;
        public String elmStatus = "OFFLINE";
        public int rxCount = 0;

        public boolean isCngMode = false;
        public double rpm = 0.0;
        public double speedKmh = 0.0;
        public String gear = "N";
        public double odometerKm = 0.0;
        public double tripAKm = 0.0;

        public double petrolInstKmL = 0.0;
        public double petrolAvgKmL = 0.0;
        public double petrolRateLh = 0.0;

        public double cngInstKmKg = 0.0;
        public double cngAvgKmKg = 0.0;
        public double cngRateKgh = 0.0;

        public double coolantC = 0.0;
        public double intakeAirC = 0.0;
        public double batteryV = 0.0;
        public double engineLoadPct = 0.0;
        public double throttlePct = 0.0;
        public double mapKpa = 0.0;
        public double stftPct = 0.0;
        public double ltftPct = 0.0;

        public int ecoScore = 88;
        public int speedLimitKmh = 60;
        public int dtcCount = 0;
        public boolean rightDialTelemetryMode = false;
        public float mapScrollOffset = 0f;
    }

    private ClusterData data = new ClusterData();
    private InteractionListener listener;
    private float displayedRpm = 0f;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final Path tmpPath = new Path();

    private final RectF hitPetrolPill = new RectF();
    private final RectF hitCngPill = new RectF();
    private final RectF hitLeftDial = new RectF();
    private final RectF hitRightDial = new RectF();
    private final RectF hitTripPod = new RectF();
    private final RectF hitOdoBox = new RectF();

    private final SimpleDateFormat dateFmt = new SimpleDateFormat("dd/MM/yyyy", Locale.US);
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);

    private static final int COL_BG_TOP = 0xFF0A0E13;
    private static final int COL_BG_BOT = 0xFF141A22;
    private static final int COL_CYAN = 0xFF38D4F5;
    private static final int COL_CNG_GREEN = 0xFF4ADE80;
    private static final int COL_REDLINE = 0xFFEF4444;
    private static final int COL_NEEDLE = 0xFFFF4D2E;
    private static final int COL_AMBER = 0xFFF59E0B;
    private static final int COL_DIM_TEXT = 0xFF94A3B8;
    private static final int COL_WHITE = 0xFFFFFFFF;

    public Dashboard2ClusterView(Context context) {
        super(context);
        init();
    }

    public Dashboard2ClusterView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public Dashboard2ClusterView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        pFill.setStyle(Paint.Style.FILL);
        pStroke.setStyle(Paint.Style.STROKE);
        pGlow.setStyle(Paint.Style.STROKE);
        pText.setStyle(Paint.Style.FILL);
        pText.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    }

    public void setInteractionListener(InteractionListener listener) {
        this.listener = listener;
    }

    public void updateData(ClusterData newData) {
        if (newData != null) {
            this.data = newData;
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP && listener != null) {
            float x = event.getX();
            float y = event.getY();
            if (hitPetrolPill.contains(x, y)) {
                listener.onFuelModeSelected(false);
                performClick();
                return true;
            }
            if (hitCngPill.contains(x, y)) {
                listener.onFuelModeSelected(true);
                performClick();
                return true;
            }
            if (hitTripPod.contains(x, y)) {
                listener.onTripPodClicked();
                performClick();
                return true;
            }
            if (hitOdoBox.contains(x, y)) {
                listener.onOdometerClicked();
                performClick();
                return true;
            }
            if (hitLeftDial.contains(x, y)) {
                listener.onFuelModeSelected(!data.isCngMode);
                performClick();
                return true;
            }
            if (hitRightDial.contains(x, y)) {
                listener.onRightDialClicked();
                performClick();
                return true;
            }
        }
        return true;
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

        // Smooth 60 FPS needle interpolation
        float targetRpm = (float) Math.max(0.0, Math.min(8000.0, data.rpm));
        float diff = targetRpm - displayedRpm;
        if (Math.abs(diff) > 8f) {
            displayedRpm += diff * 0.25f;
            postInvalidateOnAnimation();
        } else {
            displayedRpm = targetRpm;
        }

        // Background gradient
        pFill.setShader(new LinearGradient(0, 0, 0, h, COL_BG_TOP, COL_BG_BOT, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, pFill);
        pFill.setShader(null);

        // Proportional 3-dial cluster geometry
        float topBarH = h * 0.12f;
        float centerCy = h * 0.54f;
        float centerCx = w * 0.50f;
        float centerR = Math.min(h * 0.43f, w * 0.235f);

        float sideR = centerR * 0.88f;
        float leftCx = Math.max(sideR + w * 0.015f, centerCx - centerR * 1.48f);
        float rightCx = Math.min(w - sideR - w * 0.015f, centerCx + centerR * 1.48f);
        float sideCy = centerCy + centerR * 0.04f;

        float podR = centerR * 0.25f;
        float podY = Math.min(h - podR * 0.92f, centerCy + centerR * 0.84f);
        float leftPodX = centerCx - centerR * 0.86f;
        float rightPodX = centerCx + centerR * 0.86f;

        hitLeftDial.set(leftCx - sideR, sideCy - sideR, leftCx + sideR, sideCy + sideR);
        hitRightDial.set(rightCx - sideR, sideCy - sideR, rightCx + sideR, sideCy + sideR);
        hitTripPod.set(leftPodX - podR, podY - podR, leftPodX + podR, podY + podR);

        drawTopBar(canvas, w, topBarH, centerCx);
        drawLeftFuelDial(canvas, leftCx, sideCy, sideR);
        drawRightMapOrTelemetryDial(canvas, rightCx, sideCy, sideR);
        drawCenterTachometerDial(canvas, centerCx, centerCy, centerR);

        // Bottom flanking small metallic pods
        drawSmallMetallicPod(canvas, leftPodX, podY, podR,
                String.format(Locale.US, "%.1f KM", data.tripAKm), "TRIP A", COL_WHITE);
        String tempStr = String.format(Locale.US, "%.1f °C", data.intakeAirC);
        String voltStr = data.batteryV > 1.0
                ? String.format(Locale.US, "%.1fV", data.batteryV)
                : "--.-V";
        drawSmallMetallicPod(canvas, rightPodX, podY, podR, tempStr, voltStr, COL_WHITE);

        // Bottom flank numeric indicators (Engine Load % and Coolant °C)
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTextSize(podR * 0.42f);
        pText.setColor(COL_WHITE);
        canvas.drawText(String.format(Locale.US, "%.0f%%", data.engineLoadPct),
                centerCx - centerR * 0.48f, h * 0.955f, pText);
        pText.setColor(data.coolantC >= 98.0 ? COL_REDLINE : COL_WHITE);
        canvas.drawText(String.format(Locale.US, "%.0f °C", data.coolantC),
                centerCx + centerR * 0.48f, h * 0.955f, pText);
    }

    private void drawTopBar(Canvas canvas, int w, float topH, float centerCx) {
        pStroke.setColor(0xFF2B3440);
        pStroke.setStrokeWidth(2f);
        canvas.drawLine(0, topH, w, topH, pStroke);

        // Center beveled plaque
        float plaqueW = w * 0.24f;
        float plaqueH = topH * 1.15f;
        tmpPath.reset();
        tmpPath.moveTo(centerCx - plaqueW * 0.56f, 0);
        tmpPath.lineTo(centerCx + plaqueW * 0.56f, 0);
        tmpPath.lineTo(centerCx + plaqueW * 0.46f, plaqueH);
        tmpPath.lineTo(centerCx - plaqueW * 0.46f, plaqueH);
        tmpPath.close();

        pFill.setShader(new LinearGradient(0, 0, 0, plaqueH, 0xFF2B3542, 0xFF151C24, Shader.TileMode.CLAMP));
        canvas.drawPath(tmpPath, pFill);
        pFill.setShader(null);
        pStroke.setColor(0xFF5A6776);
        pStroke.setStrokeWidth(2f);
        canvas.drawPath(tmpPath, pStroke);

        pText.setTextAlign(Paint.Align.CENTER);
        pText.setColor(COL_WHITE);
        pText.setTextSize(topH * 0.40f);
        canvas.drawText("DASHBOARD 2", centerCx, plaqueH * 0.48f, pText);
        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(topH * 0.23f);
        canvas.drawText("ALTO 800 | 3-CYL 796cc", centerCx, plaqueH * 0.82f, pText);

        // Left warning & fuel indicator chips
        float iconY = topH * 0.54f;
        float iconStep = w * 0.043f;
        float startX = w * 0.075f;
        float iconSz = topH * 0.34f;

        boolean lowBatt = data.connected && data.batteryV > 1.0 && data.batteryV < 12.1;
        boolean hasDtc = data.dtcCount > 0;
        boolean overheat = data.coolantC >= 98.0;
        boolean highRpm = data.rpm >= 5500.0;

        drawWarningChip(canvas, startX, iconY, iconSz, "OIL", highRpm ? COL_REDLINE : 0xFF334155);
        drawWarningChip(canvas, startX + iconStep, iconY, iconSz, "BAT", lowBatt ? COL_REDLINE : 0xFF334155);
        drawWarningChip(canvas, startX + iconStep * 2, iconY, iconSz, "MIL", hasDtc ? COL_AMBER : 0xFF334155);
        drawWarningChip(canvas, startX + iconStep * 3, iconY, iconSz, "TMP", overheat ? COL_REDLINE : 0xFF334155);
        drawWarningChip(canvas, startX + iconStep * 4, iconY, iconSz, "PET", !data.isCngMode ? COL_CYAN : 0xFF334155);
        drawWarningChip(canvas, startX + iconStep * 5, iconY, iconSz, "CNG", data.isCngMode ? COL_CNG_GREEN : 0xFF334155);

        // Right Date, Time & OBD-II Connected Badge
        Date now = new Date();
        pText.setTextAlign(Paint.Align.RIGHT);
        pText.setColor(COL_WHITE);
        pText.setTextSize(topH * 0.42f);
        canvas.drawText(dateFmt.format(now) + "   " + timeFmt.format(now), w * 0.895f, topH * 0.66f, pText);

        float pillW = w * 0.088f;
        float pillH = topH * 0.66f;
        float pillX = w * 0.905f;
        float pillY = (topH - pillH) * 0.5f;
        tmpRect.set(pillX, pillY, pillX + pillW, pillY + pillH);
        pFill.setColor(data.connected ? 0x3310B981 : 0x33EF4444);
        canvas.drawRoundRect(tmpRect, pillH * 0.25f, pillH * 0.25f, pFill);
        pStroke.setColor(data.connected ? COL_CYAN : COL_REDLINE);
        pStroke.setStrokeWidth(2f);
        canvas.drawRoundRect(tmpRect, pillH * 0.25f, pillH * 0.25f, pStroke);

        pText.setTextAlign(Paint.Align.CENTER);
        pText.setColor(COL_WHITE);
        pText.setTextSize(pillH * 0.34f);
        canvas.drawText("OBD-II", tmpRect.centerX(), pillY + pillH * 0.44f, pText);
        pText.setColor(data.connected ? COL_CYAN : COL_REDLINE);
        pText.setTextSize(pillH * 0.26f);
        canvas.drawText(data.connected ? "CONNECTED" : "OFFLINE", tmpRect.centerX(), pillY + pillH * 0.80f, pText);
    }

    private void drawWarningChip(Canvas canvas, float cx, float cy, float size, String label, int color) {
        tmpRect.set(cx - size * 1.15f, cy - size * 0.72f, cx + size * 1.15f, cy + size * 0.72f);
        pFill.setColor((color & 0x00FFFFFF) | 0x26000000);
        canvas.drawRoundRect(tmpRect, size * 0.25f, size * 0.25f, pFill);
        pStroke.setColor(color);
        pStroke.setStrokeWidth(2f);
        canvas.drawRoundRect(tmpRect, size * 0.25f, size * 0.25f, pStroke);

        pText.setTextAlign(Paint.Align.CENTER);
        pText.setColor(color);
        pText.setTextSize(size * 0.72f);
        canvas.drawText(label, cx, cy + size * 0.26f, pText);
    }

    private void drawMetallicBezel(Canvas canvas, float cx, float cy, float outerR, float bezelW) {
        pFill.setColor(0x99000000);
        canvas.drawCircle(cx, cy + bezelW * 0.15f, outerR + bezelW * 0.15f, pFill);

        int[] steel = {0xFF2B313A, 0xFFB8C4D0, 0xFF475569, 0xFFE2E8F0, 0xFF334155, 0xFFCBD5E1, 0xFF2B313A};
        pFill.setShader(new SweepGradient(cx, cy, steel, null));
        canvas.drawCircle(cx, cy, outerR, pFill);
        pFill.setShader(null);

        pStroke.setColor(0xFF0F172A);
        pStroke.setStrokeWidth(bezelW * 0.22f);
        canvas.drawCircle(cx, cy, outerR - bezelW * 0.85f, pStroke);

        float innerR = outerR - bezelW;
        pFill.setShader(new RadialGradient(cx, cy, innerR, 0xFF141C25, 0xFF070A0E, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, innerR, pFill);
        pFill.setShader(null);
    }

    private void drawLeftFuelDial(Canvas canvas, float cx, float cy, float r) {
        float bezelW = r * 0.095f;
        drawMetallicBezel(canvas, cx, cy, r, bezelW);
        float innerR = r - bezelW;

        canvas.save();
        tmpPath.reset();
        tmpPath.addCircle(cx, cy, innerR - 2f, Path.Direction.CW);
        canvas.clipPath(tmpPath);

        // Petrol top wash & CNG bottom wash
        pFill.setShader(new LinearGradient(cx, cy - innerR, cx, cy - innerR * 0.12f,
                data.isCngMode ? 0x181B2C38 : 0x550EA5E9, 0x05000000, Shader.TileMode.CLAMP));
        canvas.drawRect(cx - innerR, cy - innerR, cx + innerR, cy - innerR * 0.12f, pFill);

        pFill.setShader(new LinearGradient(cx, cy + innerR * 0.12f, cx, cy + innerR,
                0x05000000, data.isCngMode ? 0x5510B981 : 0x18102A20, Shader.TileMode.CLAMP));
        canvas.drawRect(cx - innerR, cy + innerR * 0.12f, cx + innerR, cy + innerR, pFill);
        pFill.setShader(null);

        pStroke.setColor(0x5564748B);
        pStroke.setStrokeWidth(1.5f);
        canvas.drawLine(cx - innerR * 0.88f, cy - innerR * 0.18f, cx + innerR * 0.52f, cy - innerR * 0.18f, pStroke);
        canvas.drawLine(cx - innerR * 0.88f, cy + innerR * 0.18f, cx + innerR * 0.52f, cy + innerR * 0.18f, pStroke);

        // PETROL (Top)
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setColor(COL_CYAN);
        pText.setTextSize(innerR * 0.11f);
        canvas.drawText("PETROL", cx - innerR * 0.54f, cy - innerR * 0.56f, pText);

        pText.setColor(COL_WHITE);
        pText.setTextSize(innerR * 0.22f);
        canvas.drawText(String.format(Locale.US, "%.1f", data.petrolInstKmL),
                cx - innerR * 0.54f, cy - innerR * 0.36f, pText);
        pText.setColor(COL_CYAN);
        pText.setTextSize(innerR * 0.095f);
        canvas.drawText("KM/L", cx - innerR * 0.02f, cy - innerR * 0.36f, pText);

        drawSegmentedBar(canvas, cx - innerR * 0.54f, cy - innerR * 0.30f, innerR * 0.85f, innerR * 0.055f,
                (float) Math.min(1.0, data.petrolInstKmL / 30.0), COL_CYAN);

        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.085f);
        canvas.drawText(String.format(Locale.US, "RATE: %.2f L/H", data.petrolRateLh),
                cx - innerR * 0.54f, cy - innerR * 0.21f, pText);

        // MIDDLE AVERAGES & ACTIVE MODE
        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.075f);
        canvas.drawText("MODE", cx - innerR * 0.78f, cy - innerR * 0.05f, pText);

        tmpRect.set(cx - innerR * 0.82f, cy - innerR * 0.01f, cx - innerR * 0.42f, cy + innerR * 0.13f);
        int modeCol = data.isCngMode ? COL_CNG_GREEN : COL_CYAN;
        pFill.setColor((modeCol & 0x00FFFFFF) | 0x30000000);
        canvas.drawRoundRect(tmpRect, 8f, 8f, pFill);
        pStroke.setColor(modeCol);
        pStroke.setStrokeWidth(1.8f);
        canvas.drawRoundRect(tmpRect, 8f, 8f, pStroke);

        pText.setTextAlign(Paint.Align.CENTER);
        pText.setColor(COL_WHITE);
        pText.setTextSize(innerR * 0.085f);
        canvas.drawText(data.isCngMode ? "CNG" : "PETROL", tmpRect.centerX(), tmpRect.centerY() + innerR * 0.03f, pText);

        pText.setTextAlign(Paint.Align.LEFT);
        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.072f);
        canvas.drawText("FUEL CONS. AVG:", cx - innerR * 0.34f, cy - innerR * 0.06f, pText);

        pText.setColor(COL_WHITE);
        pText.setTextSize(innerR * 0.115f);
        canvas.drawText(String.format(Locale.US, "%.1f", data.petrolAvgKmL), cx - innerR * 0.34f, cy + innerR * 0.06f, pText);
        canvas.drawText(String.format(Locale.US, "%.1f", data.cngAvgKmKg), cx + innerR * 0.05f, cy + innerR * 0.06f, pText);

        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.068f);
        canvas.drawText("KM/L", cx - innerR * 0.34f, cy + innerR * 0.145f, pText);
        canvas.drawText("KM/KG", cx + innerR * 0.05f, cy + innerR * 0.145f, pText);

        // CNG (Bottom)
        pText.setColor(COL_CNG_GREEN);
        pText.setTextSize(innerR * 0.11f);
        canvas.drawText("CNG (EST)", cx - innerR * 0.54f, cy + innerR * 0.33f, pText);

        pText.setColor(COL_WHITE);
        pText.setTextSize(innerR * 0.22f);
        canvas.drawText(String.format(Locale.US, "%.1f", data.cngInstKmKg),
                cx - innerR * 0.54f, cy + innerR * 0.53f, pText);
        pText.setColor(COL_CNG_GREEN);
        pText.setTextSize(innerR * 0.09f);
        canvas.drawText("KM/KG", cx - innerR * 0.02f, cy + innerR * 0.53f, pText);

        drawSegmentedBar(canvas, cx - innerR * 0.54f, cy + innerR * 0.58f, innerR * 0.85f, innerR * 0.055f,
                (float) Math.min(1.0, data.cngInstKmKg / 40.0), COL_CNG_GREEN);

        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.085f);
        canvas.drawText(String.format(Locale.US, "RATE: %.2f KG/H", data.cngRateKgh),
                cx - innerR * 0.54f, cy + innerR * 0.72f, pText);

        pText.setTextAlign(Paint.Align.CENTER);
        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.07f);
        canvas.drawText("HI", cx + innerR * 0.62f, cy - innerR * 0.38f, pText);
        canvas.drawText("LO", cx + innerR * 0.62f, cy + innerR * 0.44f, pText);

        canvas.restore();
    }

    private void drawSegmentedBar(Canvas canvas, float x, float y, float w, float h, float frac, int activeCol) {
        int segs = 8;
        float gap = 4f;
        float segW = (w - gap * (segs - 1)) / segs;
        int lit = Math.round(Math.max(0f, Math.min(1f, frac)) * segs);
        for (int i = 0; i < segs; i++) {
            pFill.setColor(i < lit ? activeCol : 0xFF263240);
            tmpRect.set(x + i * (segW + gap), y, x + i * (segW + gap) + segW, y + h);
            canvas.drawRoundRect(tmpRect, 3f, 3f, pFill);
        }
    }

    private void drawCenterTachometerDial(Canvas canvas, float cx, float cy, float r) {
        float bezelW = r * 0.095f;
        drawMetallicBezel(canvas, cx, cy, r, bezelW);
        float innerR = r - bezelW;

        float startAngle = 135f;
        float sweepAngle = 270f;

        // Glowing inner ring
        int themeGlow = data.isCngMode ? COL_CNG_GREEN : COL_CYAN;
        float ringR = innerR * 0.60f;
        tmpRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
        pGlow.setColor((themeGlow & 0x00FFFFFF) | 0x44000000);
        pGlow.setStrokeWidth(innerR * 0.055f);
        canvas.drawArc(tmpRect, startAngle, sweepAngle, false, pGlow);
        pGlow.setColor(themeGlow);
        pGlow.setStrokeWidth(innerR * 0.018f);
        canvas.drawArc(tmpRect, startAngle, sweepAngle, false, pGlow);

        // Redline zone (6000..8000 RPM)
        float redStart = startAngle + (6f / 8f) * sweepAngle;
        float redSweep = (2f / 8f) * sweepAngle;
        float tickOuterR = innerR * 0.93f;
        tmpRect.set(cx - tickOuterR * 0.94f, cy - tickOuterR * 0.94f,
                cx + tickOuterR * 0.94f, cy + tickOuterR * 0.94f);
        pStroke.setColor(0x55EF4444);
        pStroke.setStrokeWidth(innerR * 0.07f);
        canvas.drawArc(tmpRect, redStart, redSweep, false, pStroke);

        // Ticks & 0..8 labels
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setTextSize(innerR * 0.13f);
        int totalTicks = 32;
        for (int i = 0; i <= totalTicks; i++) {
            float frac = i / (float) totalTicks;
            double rad = Math.toRadians(startAngle + frac * sweepAngle);
            boolean major = (i % 4 == 0);
            boolean redZone = (i >= 24);
            float tLen = major ? innerR * 0.11f : innerR * 0.055f;
            float r1 = tickOuterR;
            float r2 = tickOuterR - tLen;

            pStroke.setColor(redZone ? COL_REDLINE : (major ? COL_WHITE : 0xFF94A3B8));
            pStroke.setStrokeWidth(major ? 4f : 2f);
            canvas.drawLine(
                    (float) (cx + Math.cos(rad) * r2), (float) (cy + Math.sin(rad) * r2),
                    (float) (cx + Math.cos(rad) * r1), (float) (cy + Math.sin(rad) * r1),
                    pStroke);

            if (major) {
                int label = i / 4;
                float nr = innerR * 0.74f;
                float nx = (float) (cx + Math.cos(rad) * nr);
                float ny = (float) (cy + Math.sin(rad) * nr) + innerR * 0.045f;
                pText.setColor(redZone ? COL_REDLINE : COL_WHITE);
                canvas.drawText(String.valueOf(label), nx, ny, pText);
            }
        }

        // Interactive Petrol / CNG Mode Pills
        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.068f);
        canvas.drawText("FUEL MODE:", cx, cy - innerR * 0.42f, pText);

        float pillW = innerR * 0.34f;
        float pillH = innerR * 0.13f;
        float pillTop = cy - innerR * 0.38f;
        hitPetrolPill.set(cx - pillW - 6f, pillTop, cx - 6f, pillTop + pillH);
        hitCngPill.set(cx + 6f, pillTop, cx + pillW + 6f, pillTop + pillH);

        pFill.setColor(!data.isCngMode ? 0x4438D4F5 : 0xFF151E28);
        canvas.drawRoundRect(hitPetrolPill, 8f, 8f, pFill);
        pStroke.setColor(!data.isCngMode ? COL_CYAN : 0xFF334155);
        pStroke.setStrokeWidth(2f);
        canvas.drawRoundRect(hitPetrolPill, 8f, 8f, pStroke);
        pText.setColor(!data.isCngMode ? COL_WHITE : COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.075f);
        canvas.drawText("PETROL", hitPetrolPill.centerX(), hitPetrolPill.centerY() + innerR * 0.028f, pText);

        pFill.setColor(data.isCngMode ? 0x444ADE80 : 0xFF151E28);
        canvas.drawRoundRect(hitCngPill, 8f, 8f, pFill);
        pStroke.setColor(data.isCngMode ? COL_CNG_GREEN : 0xFF334155);
        pStroke.setStrokeWidth(2f);
        canvas.drawRoundRect(hitCngPill, 8f, 8f, pStroke);
        pText.setColor(data.isCngMode ? COL_WHITE : COL_DIM_TEXT);
        canvas.drawText("CNG", hitCngPill.centerX(), hitCngPill.centerY() + innerR * 0.028f, pText);

        pText.setColor(themeGlow);
        pText.setTextSize(innerR * 0.058f);
        canvas.drawText(data.isCngMode ? "[CNG MODE ACTIVE - EST]" : "[PETROL MODE ACTIVE]",
                cx, pillTop + pillH + innerR * 0.085f, pText);

        // Large Digital Speed
        pText.setColor(COL_WHITE);
        pText.setTextSize(innerR * 0.33f);
        canvas.drawText(String.format(Locale.US, "%.0f", data.speedKmh), cx, cy + innerR * 0.14f, pText);
        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.085f);
        canvas.drawText("KM/H", cx, cy + innerR * 0.25f, pText);

        // Estimated Gear Box
        float gearW = innerR * 0.20f;
        float gearH = innerR * 0.16f;
        tmpRect.set(cx - gearW * 0.5f, cy + innerR * 0.30f, cx + gearW * 0.5f, cy + innerR * 0.30f + gearH);
        pFill.setColor(0xFF1A222D);
        canvas.drawRoundRect(tmpRect, 8f, 8f, pFill);
        pStroke.setColor(0xFF64748B);
        pStroke.setStrokeWidth(2f);
        canvas.drawRoundRect(tmpRect, 8f, 8f, pStroke);
        pText.setColor(COL_WHITE);
        pText.setTextSize(innerR * 0.115f);
        canvas.drawText(data.gear, tmpRect.centerX(), tmpRect.centerY() + innerR * 0.042f, pText);

        // Odometer Box (Tap to set actual starting odometer)
        float odoW = innerR * 0.56f;
        float odoH = innerR * 0.18f;
        hitOdoBox.set(cx - odoW * 0.5f, cy + innerR * 0.50f, cx + odoW * 0.5f, cy + innerR * 0.50f + odoH);
        pFill.setColor(0xFF0E151E);
        canvas.drawRoundRect(hitOdoBox, 8f, 8f, pFill);
        pStroke.setColor(0xFF334155);
        pStroke.setStrokeWidth(1.5f);
        canvas.drawRoundRect(hitOdoBox, 8f, 8f, pStroke);
        pText.setColor(COL_WHITE);
        pText.setTextSize(innerR * 0.095f);
        canvas.drawText(String.format(Locale.US, "%06d", Math.round(data.odometerKm)),
                hitOdoBox.centerX(), hitOdoBox.top + odoH * 0.52f, pText);
        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(innerR * 0.062f);
        canvas.drawText("KM", hitOdoBox.centerX(), hitOdoBox.top + odoH * 0.88f, pText);

        pText.setColor(0xFF64748B);
        pText.setTextSize(innerR * 0.062f);
        canvas.drawText("3-CYLINDER F8D ENGINE", cx, cy + innerR * 0.82f, pText);

        // Glowing Tachometer Needle
        float rpmFrac = Math.max(0f, Math.min(1f, displayedRpm / 8000f));
        double needleRad = Math.toRadians(startAngle + rpmFrac * sweepAngle);
        float tipR = innerR * 0.89f;
        float tailR = innerR * 0.42f;
        float x1 = (float) (cx + Math.cos(needleRad) * tailR);
        float y1 = (float) (cy + Math.sin(needleRad) * tailR);
        float x2 = (float) (cx + Math.cos(needleRad) * tipR);
        float y2 = (float) (cy + Math.sin(needleRad) * tipR);

        pGlow.setColor(0x66FF3D00);
        pGlow.setStrokeWidth(innerR * 0.055f);
        pGlow.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(x1, y1, x2, y2, pGlow);

        pStroke.setColor(COL_NEEDLE);
        pStroke.setStrokeWidth(innerR * 0.025f);
        pStroke.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(x1, y1, x2, y2, pStroke);
        pStroke.setStrokeCap(Paint.Cap.BUTT);
        pGlow.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawRightMapOrTelemetryDial(Canvas canvas, float cx, float cy, float r) {
        float bezelW = r * 0.095f;
        drawMetallicBezel(canvas, cx, cy, r, bezelW);
        float innerR = r - bezelW;

        canvas.save();
        tmpPath.reset();
        tmpPath.addCircle(cx, cy, innerR - 2f, Path.Direction.CW);
        canvas.clipPath(tmpPath);

        if (!data.rightDialTelemetryMode) {
            pFill.setColor(0xFFE5E9EF);
            canvas.drawCircle(cx, cy, innerR, pFill);

            float scroll = data.mapScrollOffset % (innerR * 0.5f);
            pFill.setColor(0xFFD5DCE4);
            float blockStep = innerR * 0.50f;
            for (int gx = -2; gx <= 2; gx++) {
                for (int gy = -3; gy <= 3; gy++) {
                    float bx = cx + gx * blockStep - innerR * 0.14f;
                    float by = cy + gy * blockStep + scroll - innerR * 0.14f;
                    tmpRect.set(bx, by, bx + blockStep * 0.62f, by + blockStep * 0.62f);
                    canvas.drawRoundRect(tmpRect, 6f, 6f, pFill);
                }
            }

            pStroke.setColor(0xFFFFFFFF);
            pStroke.setStrokeWidth(innerR * 0.14f);
            canvas.drawLine(cx, cy - innerR, cx, cy + innerR, pStroke);
            pStroke.setColor(0xFF94A3B8);
            pStroke.setStrokeWidth(3f);
            canvas.drawLine(cx - innerR * 0.07f, cy - innerR, cx - innerR * 0.07f, cy + innerR, pStroke);
            canvas.drawLine(cx + innerR * 0.07f, cy - innerR, cx + innerR * 0.07f, cy + innerR, pStroke);

            // Red navigation chevron
            float arrowY = cy + innerR * 0.20f;
            float arrowSz = innerR * 0.16f;
            tmpPath.reset();
            tmpPath.moveTo(cx, arrowY - arrowSz);
            tmpPath.lineTo(cx + arrowSz * 0.72f, arrowY + arrowSz * 0.78f);
            tmpPath.lineTo(cx, arrowY + arrowSz * 0.35f);
            tmpPath.lineTo(cx - arrowSz * 0.72f, arrowY + arrowSz * 0.78f);
            tmpPath.close();
            pFill.setColor(0xFFDC2626);
            canvas.drawPath(tmpPath, pFill);
            pStroke.setColor(COL_WHITE);
            pStroke.setStrokeWidth(2.5f);
            canvas.drawPath(tmpPath, pStroke);

            // ECO SCORE pill
            tmpRect.set(cx - innerR * 0.48f, cy - innerR * 0.80f, cx + innerR * 0.48f, cy - innerR * 0.60f);
            pFill.setColor(0xDD111827);
            canvas.drawRoundRect(tmpRect, 14f, 14f, pFill);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setColor(COL_CNG_GREEN);
            pText.setTextSize(innerR * 0.095f);
            canvas.drawText("ECO SCORE: " + data.ecoScore + "%", tmpRect.centerX(), tmpRect.centerY() + innerR * 0.032f, pText);

            // SPEED LIMIT card
            tmpRect.set(cx + innerR * 0.36f, cy - innerR * 0.24f, cx + innerR * 0.96f, cy + innerR * 0.26f);
            pFill.setColor(0xEE111827);
            canvas.drawRoundRect(tmpRect, 12f, 12f, pFill);
            pStroke.setColor(0xFF64748B);
            pStroke.setStrokeWidth(2f);
            canvas.drawRoundRect(tmpRect, 12f, 12f, pStroke);

            pText.setColor(COL_DIM_TEXT);
            pText.setTextSize(innerR * 0.072f);
            canvas.drawText("LIMIT", tmpRect.centerX(), tmpRect.top + innerR * 0.13f, pText);
            pText.setColor(COL_WHITE);
            pText.setTextSize(innerR * 0.17f);
            canvas.drawText(String.valueOf(data.speedLimitKmh), tmpRect.centerX(), tmpRect.top + innerR * 0.32f, pText);
            pText.setColor(COL_CYAN);
            pText.setTextSize(innerR * 0.062f);
            canvas.drawText("TAP: ECU", tmpRect.centerX(), tmpRect.bottom - innerR * 0.05f, pText);
        } else {
            // Live ECU Telemetry View (tap right dial to switch back)
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setColor(COL_CYAN);
            pText.setTextSize(innerR * 0.105f);
            canvas.drawText("ALTO 800 ECU LIVE", cx, cy - innerR * 0.56f, pText);

            String[] rows = {
                String.format(Locale.US, "MAP: %.1f kPa", data.mapKpa),
                String.format(Locale.US, "THROTTLE: %.0f%%", data.throttlePct),
                String.format(Locale.US, "STFT: %+.1f%%", data.stftPct),
                String.format(Locale.US, "LTFT: %+.1f%%", data.ltftPct),
                String.format(Locale.US, "COOLANT: %.0f °C", data.coolantC),
                String.format(Locale.US, "RX PKTS: %d", data.rxCount)
            };
            pText.setColor(COL_WHITE);
            pText.setTextSize(innerR * 0.105f);
            float startY = cy - innerR * 0.34f;
            float rowStep = innerR * 0.165f;
            for (int i = 0; i < rows.length; i++) {
                canvas.drawText(rows[i], cx, startY + i * rowStep, pText);
            }
            pText.setColor(COL_DIM_TEXT);
            pText.setTextSize(innerR * 0.07f);
            canvas.drawText("TAP FOR MAP VIEW", cx, cy + innerR * 0.72f, pText);
        }

        canvas.restore();
    }

    private void drawSmallMetallicPod(Canvas canvas, float cx, float cy, float r,
                                      String topText, String botText, int topCol) {
        drawMetallicBezel(canvas, cx, cy, r, r * 0.14f);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setColor(topCol);
        pText.setTextSize(r * 0.34f);
        canvas.drawText(topText, cx, cy - r * 0.05f, pText);
        pText.setColor(COL_DIM_TEXT);
        pText.setTextSize(r * 0.27f);
        canvas.drawText(botText, cx, cy + r * 0.34f, pText);
    }
}