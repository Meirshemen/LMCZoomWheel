package com.lmc.zoomwheel;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("LMC Zoom Wheel (Overlay v3)");
        title.setTextSize(20f);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("\nWorks outside LMC 9.6 so PairIP never crashes.\n\n"
                + "1. Disable LMC Zoom Wheel in LSPosed/Vector.\n"
                + "2. Tap the button below and enable 'LMC Zoom Wheel' in Accessibility.\n"
                + "3. Open LMC 9.6 — the Zoom Wheel appears automatically.");
        desc.setTextSize(15f);
        desc.setPadding(0, pad / 2, 0, pad);
        root.addView(desc);

        Button btn = new Button(this);
        btn.setText("Open Accessibility Settings");
        btn.setOnClickListener(v -> {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });
        root.addView(btn);

        setContentView(root);
    }
}
