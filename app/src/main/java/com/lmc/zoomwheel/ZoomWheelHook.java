package com.lmc.zoomwheel;

import android.app.Activity;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class ZoomWheelHook implements IXposedHookLoadPackage {

    private static final String TARGET_PKG = "com.ss.android.ugc.aweme";
    private static final String WHEEL_TAG = "LMC_ARC_ZOOM_WHEEL_V2";

    private static WeakReference<SeekBar> zoomSeekBarRef = new WeakReference<>(null);
    private static WeakReference<SeekBar.OnSeekBarChangeListener> seekBarListenerRef = new WeakReference<>(null);
    private static WeakReference<TextView> zoomKnobRef = new WeakReference<>(null);

    private static volatile float pendingZoomAfterLensSwitch = -1f;
    private static volatile long pendingZoomTimestamp = 0L;
    private static volatile float currentLensBaseZoom = 1.0f;
    private static volatile float calibratedMaxFactor = 16.0f;

    private static final Pattern NUMBER_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)");

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;

        try {
            XposedBridge.log("[LMCZoomWheel v2] Initializing in " + lpparam.packageName);

            // 1. Capture LMC's zoom_slider SeekBar & listener cleanly
            XposedHelpers.findAndHookMethod(
                    SeekBar.class,
                    "setOnSeekBarChangeListener",
                    SeekBar.OnSeekBarChangeListener.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                SeekBar sb = (SeekBar) param.thisObject;
                                SeekBar.OnSeekBarChangeListener l = (SeekBar.OnSeekBarChangeListener) param.args[0];
                                if (sb == null || l == null) return;
                                int id = sb.getId();
                                if (id != View.NO_ID) {
                                    String entry = sb.getResources().getResourceEntryName(id);
                                    if ("zoom_slider".equals(entry)) {
                                        zoomSeekBarRef = new WeakReference<>(sb);
                                        seekBarListenerRef = new WeakReference<>(l);
                                        XposedBridge.log("[LMCZoomWheel v2] Captured zoom_slider (max=" + sb.getMax() + ")");
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
            );

            // 2. Hook Activity.onResume (guaranteed to exist) and filter for CameraActivity
            XposedHelpers.findAndHookMethod(
                    Activity.class,
                    "onResume",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Activity act = (Activity) param.thisObject;
                                if (act == null) return;
                                String cls = act.getClass().getName();
                                if (cls.contains("CameraActivity") || cls.contains("CameraLauncher")) {
                                    new Handler(Looper.getMainLooper()).postDelayed(() -> attachWheel(act), 650);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log("[LMCZoomWheel v2] onResume error: " + t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log("[LMCZoomWheel v2] init error: " + t);
        }
    }

    private static void attachWheel(Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        try {
            Resources res = act.getResources();
            String pkg = act.getPackageName();

            // Attach ONLY to android.R.id.content (plain FrameLayout) - NEVER to ConstraintLayout!
            View contentView = act.findViewById(android.R.id.content);
            if (!(contentView instanceof ViewGroup)) {
                XposedBridge.log("[LMCZoomWheel v2] android.R.id.content not found");
                return;
            }
            ViewGroup contentGroup = (ViewGroup) contentView;

            int zoomUiId = res.getIdentifier("zoom_ui", "id", pkg);
            int zoomToggleId = res.getIdentifier("zoom_toggle_ui", "id", pkg);
            int sliderBgId = res.getIdentifier("slider_background", "id", pkg);
            int toggleBkId = res.getIdentifier("toggle_btn_bk", "id", pkg);
            int toggleBkPressedId = res.getIdentifier("toggle_btn_bk_pressed", "id", pkg);
            int zoomKnobId = res.getIdentifier("zoom_knob", "id", pkg);

            View zoomUi = (zoomUiId != 0) ? act.findViewById(zoomUiId) : null;
            if (zoomKnobId != 0) {
                View k = act.findViewById(zoomKnobId);
                if (k instanceof TextView) {
                    zoomKnobRef = new WeakReference<>((TextView) k);
                }
            }

            // Visually hide buggy stock bottom pill without altering its layout or ConstraintSet
            hideVisually(act.findViewById(zoomToggleId));
            hideVisually(act.findViewById(sliderBgId));
            hideVisually(act.findViewById(toggleBkId));
            hideVisually(act.findViewById(toggleBkPressedId));

            detectActiveLensFromAuxButtons(act);

            ArcZoomWheelView wheel = contentGroup.findViewWithTag(WHEEL_TAG);
            if (wheel == null) {
                wheel = new ArcZoomWheelView(act);
                wheel.setId(View.generateViewId());
                wheel.setTag(WHEEL_TAG);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                );
                contentGroup.addView(wheel, lp);
                XposedBridge.log("[LMCZoomWheel v2] Added ArcZoomWheelView to android.R.id.content");
            }

            wheel.setAnchorView(zoomUi);
            wheel.bringToFront();
            wheel.setCurrentZoomSilently(currentLensBaseZoom);
            wheel.setOnZoomChangeListener((targetZoom, isFinal) -> handleZoomRequest(act, targetZoom, isFinal));

            if (pendingZoomAfterLensSwitch > 0f &&
                    (System.currentTimeMillis() - pendingZoomTimestamp) < 3500L) {
                final float target = pendingZoomAfterLensSwitch;
                pendingZoomAfterLensSwitch = -1f;
                final ArcZoomWheelView finalWheel = wheel;
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    try {
                        finalWheel.setCurrentZoomSilently(target);
                        applySeekBarZoom(target);
                    } catch (Throwable ignored) {}
                }, 450);
            }
        } catch (Throwable t) {
            XposedBridge.log("[LMCZoomWheel v2] attachWheel error: " + t);
        }
    }

    private static void hideVisually(View v) {
        if (v != null) {
            v.setAlpha(0f);
        }
    }

    private static void handleZoomRequest(Activity act, float targetZoom, boolean isFinal) {
        try {
            float desiredLens;
            if (targetZoom < 0.95f) {
                desiredLens = ArcZoomWheelView.UW_ZOOM;
            } else if (targetZoom >= 3.35f) {
                desiredLens = ArcZoomWheelView.TELE_ZOOM;
            } else {
                desiredLens = ArcZoomWheelView.MAIN_24MM;
            }

            boolean needLensSwitch = Math.abs(desiredLens - currentLensBaseZoom) > 0.15f;

            if (needLensSwitch) {
                if (isFinal || desiredLens == ArcZoomWheelView.UW_ZOOM || desiredLens == ArcZoomWheelView.TELE_ZOOM) {
                    View targetBtn = findAuxButtonForLens(act, desiredLens);
                    if (targetBtn != null) {
                        currentLensBaseZoom = desiredLens;
                        pendingZoomAfterLensSwitch = targetZoom;
                        pendingZoomTimestamp = System.currentTimeMillis();
                        targetBtn.performClick();
                        return;
                    }
                }
            }

            applySeekBarZoom(targetZoom);
        } catch (Throwable t) {
            XposedBridge.log("[LMCZoomWheel v2] handleZoomRequest error: " + t);
        }
    }

    private static void applySeekBarZoom(float targetZoom) {
        try {
            SeekBar sb = zoomSeekBarRef.get();
            SeekBar.OnSeekBarChangeListener l = seekBarListenerRef.get();
            if (sb == null || sb.getMax() <= 0) return;

            // Opportunistic calibration from ZoomKnob text if visible
            TextView knob = zoomKnobRef.get();
            if (knob != null && knob.getText() != null) {
                float displayed = parseFirstFloat(knob.getText().toString());
                float curFrac = sb.getProgress() / (float) sb.getMax();
                if (displayed > 1.15f && curFrac > 0.05f && curFrac < 0.95f) {
                    float estMax = (float) Math.exp(Math.log(displayed) / curFrac);
                    if (estMax >= 4.0f && estMax <= 40.0f) {
                        calibratedMaxFactor = estMax;
                    }
                }
            }

            float relativeRatio = targetZoom / currentLensBaseZoom;
            if (relativeRatio < 1.0f) relativeRatio = 1.0f;

            float maxF = Math.max(4.0f, calibratedMaxFactor);
            float frac = (float) (Math.log(relativeRatio) / Math.log(maxF));
            frac = Math.max(0f, Math.min(1f, frac));

            int progress = Math.round(frac * sb.getMax());
            sb.setProgress(progress);
            if (l != null) {
                l.onProgressChanged(sb, progress, true);
            }
        } catch (Throwable t) {
            XposedBridge.log("[LMCZoomWheel v2] applySeekBarZoom error: " + t);
        }
    }

    private static List<View> getVisibleAuxButtons(Activity act) {
        List<View> buttons = new ArrayList<>();
        Resources res = act.getResources();
        String pkg = act.getPackageName();
        String[] containerNames = { "aux_butt_vertical_left", "aux_butt_vertical_right" };
        String[] btnNames = { "AuxButton_1", "AuxButton_2", "AuxButton_3", "AuxButton_4", "AuxButton_5" };

        for (String cName : containerNames) {
            int cId = res.getIdentifier(cName, "id", pkg);
            View container = (cId != 0) ? act.findViewById(cId) : null;
            if (container == null || container.getVisibility() != View.VISIBLE) continue;

            for (String bName : btnNames) {
                int bId = res.getIdentifier(bName, "id", pkg);
                View btn = (bId != 0) ? container.findViewById(bId) : null;
                if (btn != null && btn.getVisibility() == View.VISIBLE) {
                    buttons.add(btn);
                }
            }
        }
        return buttons;
    }

    private static View findAuxButtonForLens(Activity act, float desiredLens) {
        List<View> buttons = getVisibleAuxButtons(act);
        View best = null;
        float bestDiff = Float.MAX_VALUE;

        for (View b : buttons) {
            float val = extractButtonZoom(b);
            if (val > 0f) {
                float diff = Math.abs(val - desiredLens);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = b;
                }
            }
        }
        if (best != null && bestDiff < 0.8f) return best;

        Resources res = act.getResources();
        String pkg = act.getPackageName();
        int leftId = res.getIdentifier("aux_butt_vertical_left", "id", pkg);
        View container = (leftId != 0) ? act.findViewById(leftId) : null;
        if (container == null) return null;

        String fallbackName = (desiredLens < 0.9f) ? "AuxButton_1"
                : (desiredLens > 2.5f ? "AuxButton_5" : "AuxButton_2");
        int id = res.getIdentifier(fallbackName, "id", pkg);
        return (id != 0) ? container.findViewById(id) : null;
    }

    private static void detectActiveLensFromAuxButtons(Activity act) {
        List<View> buttons = getVisibleAuxButtons(act);
        for (View b : buttons) {
            if (b.isSelected() || b.isActivated()) {
                float val = extractButtonZoom(b);
                if (val > 0f) {
                    currentLensBaseZoom = (val < 0.9f) ? ArcZoomWheelView.UW_ZOOM
                            : (val > 2.5f ? ArcZoomWheelView.TELE_ZOOM : ArcZoomWheelView.MAIN_24MM);
                    return;
                }
            }
        }
    }

    private static float extractButtonZoom(View v) {
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            if (cs != null) return parseFirstFloat(cs.toString());
        }
        return -1f;
    }

    private static float parseFirstFloat(String s) {
        if (s == null) return -1f;
        Matcher m = NUMBER_PATTERN.matcher(s);
        if (m.find()) {
            try {
                return Float.parseFloat(m.group(1));
            } catch (NumberFormatException ignored) {}
        }
        return -1f;
    }
}
