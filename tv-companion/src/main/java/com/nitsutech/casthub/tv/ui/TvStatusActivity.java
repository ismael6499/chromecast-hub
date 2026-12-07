package com.nitsutech.casthub.tv.ui;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.nitsutech.casthub.tv.CompanionApp;
import com.nitsutech.casthub.tv.R;
import com.nitsutech.casthub.tv.service.CompanionAccessibilityService;
import com.nitsutech.casthub.tv.service.CompanionHttpServer;
import com.nitsutech.casthub.tv.service.CompanionNotificationListener;

/**
 * Simple status screen on the TV confirming Companion service port and granted permissions.
 */
public class TvStatusActivity extends AppCompatActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_tv_status);
        ((CompanionApp) getApplication()).startCompanionService();

        Button btnGrant = findViewById(R.id.btnGrantProjection);
        btnGrant.setOnClickListener(v -> startActivity(new Intent(this, ProjectionTokenActivity.class)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private void refreshStatus() {
        String ip = CompanionHttpServer.getLocalIpAddress(this);
        ((TextView) findViewById(R.id.tvSubtitle)).setText(
                getString(R.string.tv_status_subtitle, ip, CompanionHttpServer.DEFAULT_PORT));

        String granted = getString(R.string.tv_status_granted);
        String missing = getString(R.string.tv_status_missing);

        boolean hasProjection = hasProjectMediaOp();
        boolean hasNotif = CompanionNotificationListener.isConnected();
        boolean hasA11y = CompanionAccessibilityService.isConnected();

        ((TextView) findViewById(R.id.tvPermProjection)).setText(
                getString(R.string.tv_perm_projection, hasProjection ? granted : missing));
        ((TextView) findViewById(R.id.tvPermNotif)).setText(
                getString(R.string.tv_perm_notif, hasNotif ? granted : missing));
        ((TextView) findViewById(R.id.tvPermA11y)).setText(
                getString(R.string.tv_perm_a11y, hasA11y ? granted : missing));
    }

    private boolean hasProjectMediaOp() {
        try {
            AppOpsManager ops = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow("android:project_media", Process.myUid(), getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }
}
