# LMCZoomWheel (LSPosed Module for LMC 9.6 on OnePlus 15)

LSPosed module built specifically for `LMC9.6_Release_1_Fix2_Aweme` (`com.ss.android.ugc.aweme`).

## Features
- **Fixes the Hebrew (RTL) bottom zoom pill bug** (`zoom_ui` forced to LTR).
- **OnePlus-style Zoom Pill + Arc Zoom Wheel** directly above the shutter button:
  - Quick taps: `0.7x` | `1x` (tap repeatedly to cycle **24mm -> 28mm -> 35mm**) | `2x` | `3.4x`
  - Drag horizontally to open the curved **Arc Zoom Wheel** with focal length readout (`mm`) and haptic ticks.
- **Automatic Lens Switching**:
  - Dragging below `0.95x` clicks LMC's native `AuxButton_1` (`0.7x` Ultrawide).
  - Dragging `1.0x - 3.3x` uses `AuxButton_2` (`1.0x` Main) + smooth SeekBar zoom.
  - Dragging `3.4x+` clicks `AuxButton_5` (`3.4x` Telephoto) + smooth SeekBar zoom.

## Build via GitHub Actions (No Android Studio needed)
1. Create a new GitHub repository and upload all files from this ZIP (keeping `.github/workflows/build.yml`).
2. Go to the **Actions** tab -> wait ~1-2 minutes for **Build LMCZoomWheel APK** to finish.
3. Download the **`LMCZoomWheel-APK`** artifact, extract and install the APK.
4. Open **LSPosed**, enable **LMC Zoom Wheel**, make sure **`com.ss.android.ugc.aweme`** (LMC 9.6) is checked in scope, and force-stop/reopen LMC 9.6.
