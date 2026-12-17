package com.lmc.zoomwheel;

import android.accessibilityservice.AccessibilityService;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/**
 * External Accessibility Overlay for LMC 9.6 (com.ss.android.ugc.aweme).
 * Zero process injection -> Google PairIP (libpairipcore.so) never crashes!
 */
public class ZoomWheelAccessibilityService extends AccessibilityService {

    private static final String TARGET_PKG = "com.ss.android.ugc.aweme";

    private WindowManager wm;
    private ArcZoomWheelView wheelView;
    private WindowManager.LayoutParams lp;
    private boolean overlayAdded = false;
    private boolean lmcActive = false;

    private float currentLensBaseZoom = 1.0f;
    private float pendingZoomAfterSwitch = -1f;
    private long pendingSwitchTime = 0L;

    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        initOverlayView();
    }

    private void initOverlayView() {
        if (wheelView != null || wm == null) return;
        float d = getResources().getDisplayMetrics().density;
        int screenH = getResources().getDisplayMetrics().heightPixels;

        wheelView = new ArcZoomWheelView(this);
        wheelView.setOnZoomChangeListener(this::handleZoomRequest);

        int overlayH = (int) (155f * d);
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayH,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        // Positioned right over LMC 9.6's bottom zoom pill (~1802px on 2772px screen)
        lp.y = (int) (screenH * 0.65f) - overlayH;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkgCs = event.getPackageName();
        String pkg = (pkgCs != null) ? pkgCs.toString() : "";

        if (TARGET_PKG.equals(pkg)) {
            if (!lmcActive) {
                lmcActive = true;
                showOverlay();
            }
            alignOverlayToZoomUi();

            if (pendingZoomAfterSwitch > 0f && (System.currentTimeMillis() - pendingSwitchTime) < 3000L) {
                final float target = pendingZoomAfterSwitch;
                pendingZoomAfterSwitch = -1f;
                handler.postDelayed(() -> applySeekBarProgress(target), 450);
            }
        } else if (!pkg.isEmpty() && !pkg.equals("com.android.systemui") && !pkg.equals(getPackageName())) {
            if (lmcActive) {
                lmcActive = false;
                hideOverlay();
            }
        }
    }

    private void alignOverlayToZoomUi() {
        if (!overlayAdded || wheelView == null || wm == null) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(TARGET_PKG + ":id/zoom_ui");
            if (nodes != null && !nodes.isEmpty()) {
                Rect r = new Rect();
                nodes.get(0).getBoundsInScreen(r);
                if (r.bottom > 400 && r.bottom < 2500) {
                    int desiredY = r.bottom - lp.height;
                    if (Math.abs(lp.y - desiredY) > 12) {
                        lp.y = desiredY;
                        wm.updateViewLayout(wheelView, lp);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private void showOverlay() {
        if (wm == null || wheelView == null) return;
        handler.post(() -> {
            try {
                if (!overlayAdded) {
                    wm.addView(wheelView, lp);
                    overlayAdded = true;
                } else {
                    wheelView.setVisibility(View.VISIBLE);
                }
            } catch (Throwable ignored) {}
        });
    }

    private void hideOverlay() {
        if (wheelView == null) return;
        handler.post(() -> {
            try {
                if (overlayAdded) {
                    wheelView.setVisibility(View.GONE);
                }
            } catch (Throwable ignored) {}
        });
    }

    private void handleZoomRequest(float targetZoom, boolean isFinal) {
        float desiredLens;
        if (targetZoom < 0.95f) {
            desiredLens = ArcZoomWheelView.UW_ZOOM;
        } else if (targetZoom >= 3.35f) {
            desiredLens = ArcZoomWheelView.TELE_ZOOM;
        } else {
            desiredLens = ArcZoomWheelView.MAIN_24MM;
        }

        boolean needSwitch = Math.abs(desiredLens - currentLensBaseZoom) > 0.15f;
        if (needSwitch) {
            if (isFinal || desiredLens == ArcZoomWheelView.UW_ZOOM || desiredLens == ArcZoomWheelView.TELE_ZOOM) {
                String btnId = (desiredLens < 0.9f) ? "AuxButton_1"
                        : (desiredLens > 2.5f ? "AuxButton_5" : "AuxButton_2");
                if (clickNodeById(TARGET_PKG + ":id/" + btnId)) {
                    currentLensBaseZoom = desiredLens;
                    pendingZoomAfterSwitch = targetZoom;
                    pendingSwitchTime = System.currentTimeMillis();
                    return;
                }
            }
        }

        applySeekBarProgress(targetZoom);
    }

    private boolean clickNodeById(String fullId) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        try {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(fullId);
            if (nodes != null) {
                for (AccessibilityNodeInfo n : nodes) {
                    if (n.isVisibleToUser() && n.isClickable()) {
                        return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void applySeekBarProgress(float targetZoom) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            List<AccessibilityNodeInfo> sliders = root.findAccessibilityNodeInfosByViewId(TARGET_PKG + ":id/zoom_slider");
            if (sliders == null || sliders.isEmpty()) return;
            AccessibilityNodeInfo slider = sliders.get(0);

            float maxVal = 1000f;
            AccessibilityNodeInfo.RangeInfo ri = slider.getRangeInfo();
            if (ri != null && ri.getMax() > 0f) {
                maxVal = ri.getMax();
            }

            float relativeRatio = Math.max(1.0f, targetZoom / currentLensBaseZoom);
            float maxZoomFactor = 16.0f;
            float frac = (float) (Math.log(relativeRatio) / Math.log(maxZoomFactor));
            frac = Math.max(0f, Math.min(1f, frac));

            Bundle args = new Bundle();
            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, frac * maxVal);
            slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onInterrupt() {
        hideOverlay();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (wm != null && wheelView != null && overlayAdded) {
            try {
                wm.removeView(wheelView);
            } catch (Throwable ignored) {}
            overlayAdded = false;
        }
    }
}
