package com.nextvo.zenitsu.ui;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Temporary launcher used to verify the Gradle toolchain before the full UI lands. */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView view = new TextView(this);
        view.setText("Zenitsu");
        setContentView(view);
    }
}
