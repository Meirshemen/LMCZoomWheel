package com.lmc.zoomwheel;

import android.app.Activity;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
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
    private static final String CAMERA_ACTIVITY =
            "com.google.android.apps.camera.legacy.app.activity.main.CameraActivity";
    private static final String WHEEL_TAG = "LMC_ARC_ZOOM_WHEEL";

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

        XposedBridge.log("[LMCZoomWheel] Loaded in " + lpparam.packageName);

        // 1. Capture LMC's zoom_slider SeekBar & listener cleanly without reflection
        XposedHelpers.findAndHookMethod(
                SeekBar.class,
                "setOnSeekBarChangeListener",
                SeekBar.OnSeekBarChangeListener.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        SeekBar sb = (SeekBar) param.thisObject;
                        SeekBar.OnSeekBarChangeListener l = (SeekBar.OnSeekBarChangeListener) param.args[0];
                        if (l == null) return;
                        try {
                            int id = sb.getId();
                            if (id != View.NO_ID) {
                                String entry = sb.getResources().getResourceEntryName(id);
                                if ("zoom_slider".equals(entry)) {
                                    zoomSeekBarRef = new WeakReference<>(sb);
                                    seekBarListenerRef = new WeakReference<>(l);
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                }
        );

        // 2. Inject ArcZoomWheelView on CameraActivity.onResume
        XposedHelpers.findAndHookMethod(
                CAMERA_ACTIVITY,
                lpparam.classLoader,
                "onResume",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Activity act = (Activity) param.thisObject;
                        new Handler(Looper.getMainLooper()).postDelayed(() -> attachWheel(act), 450);
                    }
                }
        );

        // 3. Auto-calibrate GCam's logarithmic SeekBar max factor from ZoomKnob text
        try {
            XposedHelpers.findAndHookMethod(
                    TextView.class,
                    "setText",
                    CharSequence.class,
                    TextView.BufferType.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            TextView tv = (TextView) param.thisObject;
                            TextView knob = zoomKnobRef.get();
                            if (knob == null || tv != knob) return;
                            CharSequence cs = (CharSequence) param.args[0];
                            if (cs == null) return;
                            float displayed = parseFirstFloat(cs.toString());
                            SeekBar sb = zoomSeekBarRef.get();
                            if (displayed > 1.15f && sb != null && sb.getMax() > 0) {
                                float frac = sb.getProgress() / (float) sb.getMax();
                                if (frac > 0.05f && frac < 0.95f) {
                                    float estMax = (float) Math.exp(Math.log(displayed) / frac);
                                    if (estMax >= 4.0f && estMax <= 40.0f) {
                                        calibratedMaxFactor = estMax;
                                    }
                                }
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void attachWheel(Activity act) {
        if (act == null || act.isFinishing()) return;
        try {
            Resources res = act.getResources();
            String pkg = act.getPackageName();

            int zoomAreaId = res.getIdentifier("zoom_slider_area", "id", pkg);
            int zoomUiId = res.getIdentifier("zoom_ui", "id", pkg);
            int zoomToggleId = res.getIdentifier("zoom_toggle_ui", "id", pkg);
            int sliderBgId = res.getIdentifier("slider_background", "id", pkg);
            int toggleBkId = res.getIdentifier("toggle_btn_bk", "id", pkg);
            int toggleBkPressedId = res.getIdentifier("toggle_btn_bk_pressed", "id", pkg);
            int zoomKnobId = res.getIdentifier("zoom_knob", "id", pkg);

            View zoomUi = (zoomUiId != 0) ? act.findViewById(zoomUiId) : null;
            View zoomArea = (zoomAreaId != 0) ? act.findViewById(zoomAreaId) : null;

            // Fix Hebrew RTL mirroring bug on built-in ZoomUi
            if (zoomUi != null) {
                zoomUi.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            }
            if (zoomKnobId != 0) {
                View k = act.findViewById(zoomKnobId);
                if (k instanceof TextView) {
                    zoomKnobRef = new WeakReference<>((TextView) k);
                }
            }

            // Visually hide buggy stock pill while keeping zoom_slider alive
            hideVisually(act.findViewById(zoomToggleId));
            hideVisually(act.findViewById(sliderBgId));
            hideVisually(act.findViewById(toggleBkId));
            hideVisually(act.findViewById(toggleBkPressedId));

            detectActiveLensFromAuxButtons(act);

            ViewGroup host = (zoomArea instanceof ViewGroup) ? (ViewGroup) zoomArea
                    : (zoomUi instanceof ViewGroup ? (ViewGroup) zoomUi : null);
            if (host == null) return;

            host.setClipChildren(false);
            host.setClipToPadding(false);

            float density = res.getDisplayMetrics().density;
            int wheelHeightPx = (int) (165f * density);

            ArcZoomWheelView wheel = host.findViewWithTag(WHEEL_TAG);
            if (wheel == null) {
                wheel = new ArcZoomWheelView(act);
                wheel.setTag(WHEEL_TAG);
                wheel.setElevation(24f * density);
                ViewGroup.LayoutParams lp = new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        wheelHeightPx
                );
                host.addView(wheel, lp);
            }

            final ArcZoomWheelView finalWheel = wheel;
            final View anchor = (zoomUi != null) ? zoomUi : host;
            anchor.post(() -> {
                int targetBottom = (zoomUi != null && zoomUi.getBottom() > wheelHeightPx)
                        ? zoomUi.getBottom()
                        : (host.getHeight() - (int) (60f * density));
                finalWheel.setTranslationY(Math.max(0, targetBottom - wheelHeightPx));
            });

            wheel.setCurrentZoomSilently(currentLensBaseZoom);
            wheel.setOnZoomChangeListener((targetZoom, isFinal) -> handleZoomRequest(act, targetZoom, isFinal));

            if (pendingZoomAfterLensSwitch > 0f &&
                    (System.currentTimeMillis() - pendingZoomTimestamp) < 3500L) {
                final float target = pendingZoomAfterLensSwitch;
                pendingZoomAfterLensSwitch = -1f;
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    finalWheel.setCurrentZoomSilently(target);
                    applySeekBarZoom(target);
                }, 400);
            }
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void hideVisually(View v) {
        if (v != null) {
            v.setAlpha(0f);
            v.setClickable(false);
            v.setFocusable(false);
        }
    }

    private static void handleZoomRequest(Activity act, float targetZoom, boolean isFinal) {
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
    }

    private static void applySeekBarZoom(float targetZoom) {
        SeekBar sb = zoomSeekBarRef.get();
        SeekBar.OnSeekBarChangeListener l = seekBarListenerRef.get();
        if (sb == null || sb.getMax() <= 0) return;

        float relativeRatio = targetZoom / currentLensBaseZoom;
        if (relativeRatio < 1.0f) relativeRatio = 1.0f;

        float maxF = Math.max(4.0f, calibratedMaxFactor);
        float frac = (float) (Math.log(relativeRatio) / Math.log(maxF));
        frac = Math.max(0f, Math.min(1f, frac));

        int progress = Math.round(frac * sb.getMax());
        sb.setProgress(progress);
        if (l != null) {
            try {
                l.onProgressChanged(sb, progress, true);
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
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
