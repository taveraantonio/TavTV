package com.ivantrj.glasslauncher;

import android.app.Activity;
import android.graphics.Color;
import android.media.tv.TvContract;
import android.media.tv.TvView;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Shows one physical input (HDMI, AV) full screen inside Glass, with Android's TvView.
 *
 * Fire OS 8.1.8.6 stopped Live TV from opening an input for another app ("Redirecting to
 * LiveTvSettings for CTS compliance"), and Amazon's own input player needs a signature
 * permission. TvView is the standard way any TV app shows an input, so Glass plays it itself.
 * Back closes it; other keys go to the input (HDMI-CEC devices can use the remote).
 */
public class HdmiActivity extends Activity {

    static final String EXTRA_INPUT_ID = "input_id";

    private TvView tv;
    private TextView message;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        tv = new TvView(this);
        root.addView(tv, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        message = new TextView(this);
        message.setTextColor(0xCCFFFFFF);
        message.setTextSize(22);
        message.setTypeface(Fonts.outfit(this, 300));
        root.addView(message, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);

        String inputId = getIntent().getStringExtra(EXTRA_INPUT_ID);
        if (inputId == null) { finish(); return; }
        tv.setCallback(new TvView.TvInputCallback() {
            @Override public void onVideoAvailable(String id) { message.setText(""); }
            @Override public void onVideoUnavailable(String id, int reason) {
                message.setText(R.string.hdmi_no_signal);
                Log.i("Glass", "hdmi: no video from " + id + " (reason " + reason + ")");
            }
            @Override public void onConnectionFailed(String id) {
                message.setText(R.string.cant_open);
                Log.w("Glass", "hdmi: connection failed " + id);
            }
            @Override public void onDisconnected(String id) {
                Log.w("Glass", "hdmi: disconnected " + id);
            }
        });
        tv.tune(inputId, TvContract.buildChannelUriForPassthroughInput(inputId));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event);
        // Remote keys go to the input first, so HDMI-CEC devices (console, decoder) can be driven
        return tv.dispatchKeyEvent(event) || super.dispatchKeyEvent(event);
    }

    @Override
    protected void onStop() {
        super.onStop();
        tv.reset(); // let go of the input, so the next app or Fire OS can use it
        finish();
    }
}
