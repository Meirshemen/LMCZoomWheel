package com.lmc.zoomwheel;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.Locale;

/**
 * Crash-safe overlay Zoom Pill + expandable semi-circular Arc Dial.
 * Attached to android.R.id.content (FrameLayout) so it NEVER triggers ConstraintSet crashes.
 */
public class ArcZoomWheelView extends View {

    public interface OnZoomChangeListener {
        void onZoomSelected(float targetZoom, boolean isFinal);
    }

    public static final float UW_ZOOM = 0.7f;
    public static final float MAIN_24MM = 1.0f;
    public static final float MAIN_28MM = 1.2f;
    public static final float MAIN_35MM = 1.5f;
    public static final float MAIN_2X = 2.0f;
    public static final float TELE_ZOOM = 3.4f;
    public static final float MAX_ZOOM = 20.0f;

    private static final float[] PILL_STOPS = { UW_ZOOM, MAIN_24MM, MAIN_2X, TELE_ZOOM };
    private static final float[] MAIN_CYCLE = { MAIN_24MM, MAIN_28MM, MAIN_35MM };
    private static final float[] DIAL_MAJOR_STOPS = { 0.7f, 1.0f, 1.2f, 1.5f, 2.0f, 3.4f, 5.0f, 10.0f, 20.0f };

    private final float density;
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeCirclePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint majorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pillRect = new RectF();
    private final RectF arcBgRect = new RectF();
    private final int[] myLoc = new int[2];
    private final int[] anchorLoc = new int[2];

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WeakReference<View> anchorViewRef = new WeakReference<>(null);

    private float currentZoom = MAIN_24MM;
    private int mainCycleIndex = 0;
    private boolean expanded = false;
    private boolean dragging = false;
    private float touchDownX;
    private float downZoom;
    private int lastHapticBucket = -1;
    private float lastAnchorBottomY = -1f;

    private OnZoomChangeListener listener;

    private final Runnable collapseRunnable = () -> {
        if (!dragging && expanded) {
            expanded = false;
            invalidate();
        }
    };

    public ArcZoomWheelView(Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        setLayoutDirection(LAYOUT_DIRECTION_LTR);

        bgPaint.setColor(0x99000000);
        bgPaint.setStyle(Paint.Style.FILL);

        activeCirclePaint.setColor(0xFFFFFFFF);
        activeCirclePaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        subTextPaint.setColor(0xCCFFFFFF);
        subTextPaint.setTextAlign(Paint.Align.CENTER);
        subTextPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));

        tickPaint.setColor(0x88FFFFFF);
        tickPaint.setStrokeWidth(1.5f * density);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);

        majorTickPaint.setColor(Color.WHITE);
        majorTickPaint.setStrokeWidth(2.2f * density);
        majorTickPaint.setStrokeCap(Paint.Cap.ROUND);

        indicatorPaint.setColor(0xFFFFD54F);
        indicatorPaint.setStrokeWidth(2.8f * density);
        indicatorPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setAnchorView(View anchor) {
        this.anchorViewRef = new WeakReference<>(anchor);
        invalidate();
    }

    public void setOnZoomChangeListener(OnZoomChangeListener l) {
        this.listener = l;
    }

    public void setCurrentZoomSilently(float zoom) {
        this.currentZoom = clampZoom(zoom);
        syncMainCycleIndex();
        invalidate();
    }

    private float clampZoom(float z) {
        return Math.max(UW_ZOOM, Math.min(MAX_ZOOM, z));
    }

    private void syncMainCycleIndex() {
        if (Math.abs(currentZoom - MAIN_24MM) < 0.08f) mainCycleIndex = 0;
        else if (Math.abs(currentZoom - MAIN_28MM) < 0.08f) mainCycleIndex = 1;
        else if (Math.abs(currentZoom - MAIN_35MM) < 0.08f) mainCycleIndex = 2;
    }

    private float zoomToLogPos(float z) {
        return (float) (Math.log(z / UW_ZOOM) / Math.log(MAX_ZOOM / UW_ZOOM));
    }

    private float logPosToZoom(float pos) {
        float clamped = Math.max(0f, Math.min(1f, pos));
        return (float) (UW_ZOOM * Math.pow(MAX_ZOOM / UW_ZOOM, clamped));
    }

    private int zoomToFocalMm(float z) {
        return Math.round(z * 24.0f);
    }

    private String formatZoomLabel(float z) {
        if (z < 1.0f) return "0.7x";
        if (z >= 9.95f) return Math.round(z) + "x";
        if (Math.abs(z - Math.round(z)) < 0.05f) return Math.round(z) + "x";
        return String.format(Locale.US, "%.1fx", z);
    }

    private boolean isAnchorVisible() {
        View anchor = anchorViewRef.get();
        if (anchor == null) return true;
        return anchor.isShown() && anchor.getWidth() > 0 && anchor.getHeight() > 0;
    }

    private float resolveAnchorBottomY(int h) {
        View anchor = anchorViewRef.get();
        if (anchor != null && anchor.isShown() && anchor.getHeight() > 0) {
            getLocationInWindow(myLoc);
            anchor.getLocationInWindow(anchorLoc);
            float bottom = (anchorLoc[1] - myLoc[1]) + anchor.getHeight();
            if (bottom > 100f * density && bottom < h) {
                lastAnchorBottomY = bottom;
                return bottom;
            }
        }
        if (lastAnchorBottomY > 0f) return lastAnchorBottomY;
        // Fallback: right above shutter bar (~65% down screen)
        return h * 0.65f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        try {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (!isAnchorVisible()) return;

            float baseBottomY = resolveAnchorBottomY(h);
            if (!expanded) {
                drawCollapsedPill(canvas, w, baseBottomY);
            } else {
                drawExpandedArcDial(canvas, w, baseBottomY);
            }
        } catch (Throwable ignored) {}
    }

    private void drawCollapsedPill(Canvas canvas, int w, float baseBottomY) {
        float pillH = 40f * density;
        float pillW = 204f * density;
        float left = (w - pillW) / 2f;
        float bottom = baseBottomY - 6f * density;
        float top = bottom - pillH;
        pillRect.set(left, top, left + pillW, bottom);

        bgPaint.setColor(0x99000000);
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, bgPaint);

        float slotW = pillW / PILL_STOPS.length;
        float cy = pillRect.centerY();
        float circleR = 16.5f * density;

        int activeIdx = getNearestPillIndex(currentZoom);

        for (int i = 0; i < PILL_STOPS.length; i++) {
            float cx = left + slotW * (i + 0.5f);
            boolean isActive = (i == activeIdx);

            String label;
            if (isActive) {
                canvas.drawCircle(cx, cy, circleR, activeCirclePaint);
                textPaint.setColor(Color.BLACK);
                textPaint.setTextSize(11.5f * density);
                if (i == 1 && currentZoom >= 0.95f && currentZoom < 1.85f) {
                    if (Math.abs(currentZoom - MAIN_28MM) < 0.08f) label = "28";
                    else if (Math.abs(currentZoom - MAIN_35MM) < 0.08f) label = "35";
                    else label = formatZoomLabel(currentZoom);
                } else {
                    label = formatZoomLabel(currentZoom);
                }
            } else {
                textPaint.setColor(0xEEFFFFFF);
                textPaint.setTextSize(11f * density);
                label = formatZoomLabel(PILL_STOPS[i]);
            }

            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textY = cy - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(label, cx, textY, textPaint);
        }
    }

    private void drawExpandedArcDial(Canvas canvas, int w, float baseBottomY) {
        float cx = w / 2f;
        float arcRadius = 210f * density;
        float arcCenterY = baseBottomY + arcRadius - 104f * density;

        bgPaint.setColor(0xAA000000);
        arcBgRect.set(cx - arcRadius, arcCenterY - arcRadius, cx + arcRadius, arcCenterY + arcRadius);
        canvas.drawArc(arcBgRect, 225f, 90f, true, bgPaint);

        float readoutY = arcCenterY - arcRadius - 14f * density;
        textPaint.setColor(0xFFFFD54F);
        textPaint.setTextSize(14f * density);
        String readout = formatZoomLabel(currentZoom) + "  ·  " + zoomToFocalMm(currentZoom) + "mm";
        canvas.drawText(readout, cx, readoutY, textPaint);

        float currentLog = zoomToLogPos(currentZoom);
        float degreesPerLogUnit = 140f;

        int totalTicks = 70;
        for (int i = 0; i <= totalTicks; i++) {
            float logPos = i / (float) totalTicks;
            float angleDeg = (logPos - currentLog) * degreesPerLogUnit;
            if (Math.abs(angleDeg) > 40f) continue;

            double rad = Math.toRadians(angleDeg - 90.0);
            boolean isMajor = (i % 5 == 0);
            float rOuter = arcRadius - 8f * density;
            float rInner = rOuter - (isMajor ? 14f : 8f) * density;

            float x1 = cx + (float) (rOuter * Math.cos(rad));
            float y1 = arcCenterY + (float) (rOuter * Math.sin(rad));
            float x2 = cx + (float) (rInner * Math.cos(rad));
            float y2 = arcCenterY + (float) (rInner * Math.sin(rad));

            canvas.drawLine(x1, y1, x2, y2, isMajor ? majorTickPaint : tickPaint);
        }

        subTextPaint.setTextSize(10.5f * density);
        for (float stop : DIAL_MAJOR_STOPS) {
            float logPos = zoomToLogPos(stop);
            float angleDeg = (logPos - currentLog) * degreesPerLogUnit;
            if (Math.abs(angleDeg) > 36f) continue;

            double rad = Math.toRadians(angleDeg - 90.0);
            float rOuter = arcRadius - 6f * density;
            float rInner = rOuter - 17f * density;
            float rText = rInner - 14f * density;

            float x1 = cx + (float) (rOuter * Math.cos(rad));
            float y1 = arcCenterY + (float) (rOuter * Math.sin(rad));
            float x2 = cx + (float) (rInner * Math.cos(rad));
            float y2 = arcCenterY + (float) (rInner * Math.sin(rad));
            canvas.drawLine(x1, y1, x2, y2, majorTickPaint);

            float tx = cx + (float) (rText * Math.cos(rad));
            float ty = arcCenterY + (float) (rText * Math.sin(rad)) + 3.5f * density;

            String lbl;
            if (Math.abs(stop - MAIN_28MM) < 0.02f) lbl = "28mm";
            else if (Math.abs(stop - MAIN_35MM) < 0.02f) lbl = "35mm";
            else lbl = formatZoomLabel(stop);

            boolean nearCurrent = Math.abs(stop - currentZoom) / stop < 0.06f;
            subTextPaint.setColor(nearCurrent ? 0xFFFFD54F : 0xDDFFFFFF);
            canvas.drawText(lbl, tx, ty, subTextPaint);
        }

        float rTop = arcRadius - 2f * density;
        float rBot = rTop - 22f * density;
        canvas.drawLine(cx, arcCenterY - rTop, cx, arcCenterY - rBot, indicatorPaint);
    }

    private int getNearestPillIndex(float z) {
        if (z < 0.92f) return 0;
        if (z < 1.85f) return 1;
        if (z < 3.1f) return 2;
        return 3;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        try {
            if (!isAnchorVisible()) return false;

            int action = event.getActionMasked();
            float x = event.getX();
            float y = event.getY();
            float baseBottomY = resolveAnchorBottomY(getHeight());

            if (action == MotionEvent.ACTION_DOWN) {
                if (!expanded) {
                    float hitPad = 14f * density;
                    if (x < pillRect.left - hitPad || x > pillRect.right + hitPad ||
                        y < pillRect.top - hitPad || y > pillRect.bottom + hitPad) {
                        return false;
                    }
                } else {
                    if (y < baseBottomY - 140f * density || y > baseBottomY + 12f * density) {
                        expanded = false;
                        invalidate();
                        return false;
                    }
                }

                handler.removeCallbacks(collapseRunnable);
                touchDownX = x;
                downZoom = currentZoom;
                dragging = false;
                return true;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                float dxTotal = x - touchDownX;
                if (!dragging && Math.abs(dxTotal) > 8f * density) {
                    dragging = true;
                    expanded = true;
                }

                if (dragging) {
                    float dragRangePx = 280f * density;
                    float deltaLog = -(x - touchDownX) / dragRangePx;
                    float newZoom = logPosToZoom(zoomToLogPos(downZoom) + deltaLog);

                    for (float snap : DIAL_MAJOR_STOPS) {
                        if (Math.abs(zoomToLogPos(newZoom) - zoomToLogPos(snap)) < 0.012f) {
                            newZoom = snap;
                            break;
                        }
                    }

                    if (Math.abs(newZoom - currentZoom) > 0.01f) {
                        currentZoom = newZoom;
                        int bucket = Math.round(zoomToLogPos(currentZoom) * 35f);
                        if (bucket != lastHapticBucket) {
                            lastHapticBucket = bucket;
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        }
                        if (listener != null) {
                            listener.onZoomSelected(currentZoom, false);
                        }
                        invalidate();
                    }
                }
                return true;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (!dragging) {
                    handleTap(x);
                } else {
                    dragging = false;
                    if (listener != null) {
                        listener.onZoomSelected(currentZoom, true);
                    }
                    handler.removeCallbacks(collapseRunnable);
                    handler.postDelayed(collapseRunnable, 1800);
                }
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void handleTap(float x) {
        if (!expanded) {
            float slotW = pillRect.width() / PILL_STOPS.length;
            int idx = (int) ((x - pillRect.left) / slotW);
            idx = Math.max(0, Math.min(PILL_STOPS.length - 1, idx));

            float target;
            if (idx == 1) {
                if (getNearestPillIndex(currentZoom) == 1) {
                    mainCycleIndex = (mainCycleIndex + 1) % MAIN_CYCLE.length;
                } else {
                    mainCycleIndex = 0;
                }
                target = MAIN_CYCLE[mainCycleIndex];
            } else {
                target = PILL_STOPS[idx];
            }

            currentZoom = target;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (listener != null) {
                listener.onZoomSelected(currentZoom, true);
            }
            invalidate();
        } else {
            handler.removeCallbacks(collapseRunnable);
            handler.postDelayed(collapseRunnable, 1500);
        }
    }
}
