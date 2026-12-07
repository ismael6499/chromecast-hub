package com.nitsutech.casthub.tv.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

import com.nitsutech.casthub.tv.service.CompanionForegroundService;

/**
 * Transparent helper activity that requests a fresh MediaProjection token (auto-granted when PROJECT_MEDIA=allow).
 */
public class ProjectionTokenActivity extends Activity {
    private static final int REQ_MEDIA_PROJECTION = 8765;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            CompanionForegroundService.onProjectionTokenFailed();
            finish();
            return;
        }
        try {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION);
        } catch (Exception e) {
            CompanionForegroundService.onProjectionTokenFailed();
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIA_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                CompanionForegroundService.onProjectionTokenReceived(resultCode, data);
            } else {
                CompanionForegroundService.onProjectionTokenFailed();
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
