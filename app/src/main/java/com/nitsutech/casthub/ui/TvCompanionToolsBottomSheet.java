package com.nitsutech.casthub.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.CompanionClient;
import com.nitsutech.casthub.core.model.AppShortcut;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Companion Tools modal: system diagnostics, OSD notice, URL launcher, and full installed TV apps list.
 */
public class TvCompanionToolsBottomSheet extends BottomSheetDialogFragment {
    public interface Listener {
        void onShortcutsChanged();
    }

    private static final String ARG_HOST = "host";

    private final ExecutorService executor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<CompanionClient.InstalledTvApp> allApps = new ArrayList<>();

    private CastHubApp app;
    private String host;
    private Listener listener;

    private TextView tvSystemStats;
    private TextView tvAppsLoading;
    private LinearLayout containerApps;

    public static TvCompanionToolsBottomSheet newInstance(String host) {
        TvCompanionToolsBottomSheet sheet = new TvCompanionToolsBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_HOST, host);
        sheet.setArguments(args);
        return sheet;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_tv_companion_tools, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        app = (CastHubApp) requireActivity().getApplication();
        host = getArguments() != null ? getArguments().getString(ARG_HOST, "") : "";

        tvSystemStats = view.findViewById(R.id.tvSystemStats);
        tvAppsLoading = view.findViewById(R.id.tvAppsLoading);
        containerApps = view.findViewById(R.id.containerInstalledApps);

        TextInputEditText etOsd = view.findViewById(R.id.etOsdMessage);
        MaterialButton btnOsd = view.findViewById(R.id.btnSendOsd);
        TextInputEditText etUrl = view.findViewById(R.id.etOpenUrl);
        MaterialButton btnUrl = view.findViewById(R.id.btnOpenUrl);
        TextInputEditText etSearch = view.findViewById(R.id.etSearchTvApps);

        btnOsd.setOnClickListener(v -> {
            String msg = etOsd.getText() != null ? etOsd.getText().toString().trim() : "";
            if (msg.isEmpty()) return;
            executor.execute(() -> {
                try {
                    boolean ok = app.getCompanionClient().sendOsd(host, msg);
                    mainHandler.post(() -> {
                        if (isAdded() && ok) {
                            etOsd.setText("");
                            Toast.makeText(requireContext(), R.string.msg_osd_sent, Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception ignored) {
                }
            });
        });

        btnUrl.setOnClickListener(v -> {
            String url = etUrl.getText() != null ? etUrl.getText().toString().trim() : "";
            if (url.isEmpty()) return;
            executor.execute(() -> {
                try {
                    boolean ok = app.getCompanionClient().openUrl(host, url);
                    mainHandler.post(() -> {
                        if (isAdded() && ok) {
                            etUrl.setText("");
                            Toast.makeText(requireContext(), R.string.msg_url_opened, Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception ignored) {
                }
            });
        });

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                renderFilteredApps(s != null ? s.toString() : "");
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        loadData();
    }

    @Override
    public void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private void loadData() {
        executor.execute(() -> {
            try {
                CompanionClient.SystemStats stats = app.getCompanionClient().fetchSystemStats(host);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    long uptimeMin = stats.uptimeSec / 60L;
                    tvSystemStats.setText(getString(
                            R.string.system_info_format,
                            stats.androidVersion,
                            stats.freeStorageMb,
                            stats.totalStorageMb,
                            stats.freeRamMb,
                            stats.totalRamMb,
                            uptimeMin));
                });
            } catch (Exception ignored) {
            }
        });

        executor.execute(() -> {
            try {
                List<CompanionClient.InstalledTvApp> apps = app.getCompanionClient().fetchApps(host);
                mainHandler.post(() -> {
                    if (!isAdded()) return;
                    allApps.clear();
                    allApps.addAll(apps);
                    tvAppsLoading.setVisibility(View.GONE);
                    renderFilteredApps("");
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (isAdded()) {
                        tvAppsLoading.setText(R.string.msg_companion_unavailable);
                    }
                });
            }
        });
    }

    private void renderFilteredApps(String query) {
        if (!isAdded()) return;
        containerApps.removeAllViews();
        String q = query.trim().toLowerCase(Locale.ROOT);
        LayoutInflater inflater = LayoutInflater.from(requireContext());

        for (CompanionClient.InstalledTvApp item : allApps) {
            if (!q.isEmpty()
                    && !item.label.toLowerCase(Locale.ROOT).contains(q)
                    && !item.packageName.toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            View row = inflater.inflate(R.layout.item_tv_installed_app, containerApps, false);
            ImageView ivIcon = row.findViewById(R.id.ivInstalledAppIcon);
            TextView tvLabel = row.findViewById(R.id.tvInstalledAppLabel);
            TextView tvPkg = row.findViewById(R.id.tvInstalledAppPkg);
            MaterialButton btnStop = row.findViewById(R.id.btnInstalledAppStop);

            tvLabel.setText(item.label);
            tvPkg.setText(item.packageName);

            executor.execute(() -> {
                try {
                    byte[] png = app.getCompanionClient().fetchAppIcon(host, item.packageName);
                    Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
                    if (bmp != null) {
                        mainHandler.post(() -> {
                            if (isAdded()) ivIcon.setImageBitmap(bmp);
                        });
                    }
                } catch (Exception ignored) {
                }
            });

            row.setOnClickListener(v -> executor.execute(() -> {
                try {
                    app.getCompanionClient().launchApp(host, item.packageName);
                    mainHandler.post(() -> {
                        if (isAdded()) {
                            Toast.makeText(requireContext(),
                                    getString(R.string.msg_launched_app, item.label),
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception ignored) {
                }
            }));

            row.setOnLongClickListener(v -> {
                String link = "market://launch?id=" + item.packageName;
                app.getProfileStore().upsertShortcut(
                        new AppShortcut(null, item.label, link, "custom", true));
                Toast.makeText(requireContext(),
                        getString(R.string.msg_pinned_shortcut, item.label),
                        Toast.LENGTH_SHORT).show();
                if (listener != null) {
                    listener.onShortcutsChanged();
                }
                return true;
            });

            btnStop.setOnClickListener(v -> executor.execute(() -> {
                try {
                    app.getCompanionClient().stopApp(host, item.packageName);
                    mainHandler.post(() -> {
                        if (isAdded()) {
                            Toast.makeText(requireContext(),
                                    getString(R.string.msg_stopped_app, item.label),
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception ignored) {
                }
            }));

            containerApps.addView(row);
        }
    }
}
