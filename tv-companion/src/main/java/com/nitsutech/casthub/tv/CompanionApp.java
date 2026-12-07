package com.nitsutech.casthub.tv;

import android.app.Application;
import android.content.Intent;
import android.os.Build;

import com.nitsutech.casthub.tv.service.CompanionForegroundService;

public class CompanionApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        startCompanionService();
    }

    public void startCompanionService() {
        Intent intent = new Intent(this, CompanionForegroundService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }
}
