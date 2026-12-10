package com.nitsutech.casthub.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.companion.OmniTvClient;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.discovery.NsdDiscoveryManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared Material 3 dialog helper to link an OmniTV HTTP port and security token to a TvProfile.
 */
public final class OmniTvLinkHelper {
    public interface Listener {
        void onLinked(TvProfile updated);
    }

    private OmniTvLinkHelper() {
    }

    public static void showLinkDialog(
            Context context,
            CastHubApp app,
            TvProfile tv,
            Listener listener) {
        if (tv == null) return;

        int dp = Math.round(context.getResources().getDisplayMetrics().density * 18f);
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp, dp / 2, dp, 0);

        NsdDiscoveryManager.DiscoveredOmniTv discovered =
                app.getDiscoveryManager().getDiscoveredOmniTvForHost(tv.getHost());

        TextInputLayout tilHost = new TextInputLayout(context);
        tilHost.setHint(context.getString(R.string.omnitv_link_host_hint, tv.getHost()));
        TextInputEditText etHost = new TextInputEditText(context);
        etHost.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etHost.setText(tv.getOmnitvHostOverride());
        tilHost.addView(etHost);
        root.addView(tilHost);

        TextInputLayout tilPort = new TextInputLayout(context);
        tilPort.setHint(context.getString(R.string.omnitv_link_port_hint));
        TextInputEditText etPort = new TextInputEditText(context);
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        int initialPort = tv.getOmnitvPort();
        if (discovered != null && discovered.port > 0 && !tv.hasOmniTvToken()) {
            initialPort = discovered.port;
        }
        etPort.setText(String.valueOf(initialPort));
        tilPort.addView(etPort);
        root.addView(tilPort);

        TextInputLayout tilToken = new TextInputLayout(context);
        tilToken.setHint(context.getString(R.string.omnitv_link_token_hint));
        tilToken.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        TextInputEditText etToken = new TextInputEditText(context);
        etToken.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        etToken.setText(tv.getOmnitvToken());
        tilToken.addView(etToken);
        root.addView(tilToken);

        TextView tvTestResult = new TextView(context);
        tvTestResult.setPadding(0, dp / 2, 0, dp / 4);
        tvTestResult.setTextSize(12f);
        root.addView(tvTestResult);

        MaterialButton btnTest = new MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnTest.setText(R.string.omnitv_link_test);
        root.addView(btnTest);

        ExecutorService exec = Executors.newSingleThreadExecutor();
        Handler main = new Handler(Looper.getMainLooper());

        btnTest.setOnClickListener(v -> {
            String hostVal = textOf(etHost);
            String effHost = hostVal.isEmpty() ? tv.getHost() : hostVal;
            int portVal = parsePort(textOf(etPort), tv.getOmnitvPort());
            String tokenVal = textOf(etToken);
            tvTestResult.setText(R.string.omnitv_link_testing);
            exec.execute(() -> {
                try {
                    OmniTvClient.OmniState state = app.getOmniTvClient().fetchState(effHost, portVal, tokenVal);
                    main.post(() -> tvTestResult.setText(
                            context.getString(R.string.omnitv_link_test_ok,
                                    state != null && !state.model.isEmpty() ? state.model : effHost)));
                } catch (OmniTvClient.OmniAuthException authEx) {
                    main.post(() -> tvTestResult.setText(R.string.omnitv_status_auth_error));
                } catch (Exception ex) {
                    main.post(() -> tvTestResult.setText(
                            context.getString(R.string.omnitv_status_unreachable, effHost, portVal)));
                }
            });
        });

        new MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.omnitv_link_title, tv.getName()))
                .setView(root)
                .setOnDismissListener(d -> exec.shutdownNow())
                .setNegativeButton(R.string.pairing_cancel, null)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    String hostOverride = textOf(etHost);
                    int port = parsePort(textOf(etPort), TvProfile.DEFAULT_OMNITV_PORT);
                    String token = textOf(etToken);
                    app.getProfileStore().updateOmniTvConfig(tv.getId(), hostOverride, port, token);
                    TvProfile updated = app.getProfileStore().getTvById(tv.getId());
                    Toast.makeText(context, R.string.omnitv_link_saved, Toast.LENGTH_SHORT).show();
                    if (listener != null && updated != null) {
                        listener.onLinked(updated);
                    }
                })
                .show();
    }

    private static String textOf(TextInputEditText et) {
        return et.getText() != null ? et.getText().toString().trim() : "";
    }

    private static int parsePort(String raw, int fallback) {
        try {
            int p = Integer.parseInt(raw);
            if (p >= 1024 && p <= 65535) return p;
        } catch (NumberFormatException ignored) {
        }
        return fallback > 0 ? fallback : TvProfile.DEFAULT_OMNITV_PORT;
    }
}
