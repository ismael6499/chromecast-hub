package com.nitsutech.casthub.ui;

import android.content.Context;
import android.content.DialogInterface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.nitsutech.casthub.CastHubApp;
import com.nitsutech.casthub.R;
import com.nitsutech.casthub.core.crypto.TvCertificateManager;
import com.nitsutech.casthub.core.model.TvProfile;
import com.nitsutech.casthub.core.protocol.PairingClient;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Coordinates the two-step TLS pairing handshake and 6-hex-char PIN verification dialog.
 */
public final class PairingDialogHelper {
    public interface Callback {
        void onPaired(TvProfile profile);
    }

    private PairingDialogHelper() {
    }

    public static void startPairingFlow(
            Context context,
            CastHubApp app,
            String existingTvId,
            String displayName,
            String mdnsServiceName,
            String host,
            int pairingPort,
            Callback callback) {
        View view = LayoutInflater.from(context).inflate(R.layout.dialog_pair_pin, null);
        View layoutProgress = view.findViewById(R.id.layoutPairingProgress);
        View layoutPin = view.findViewById(R.id.layoutPairingPin);
        TextView tvStatus = view.findViewById(R.id.tvPairingStatus);
        TextView tvError = view.findViewById(R.id.tvPairingError);
        TextInputLayout tilPin = view.findViewById(R.id.tilPairingPin);
        TextInputEditText etPin = view.findViewById(R.id.etPairingPin);
        etPin.setFilters(new InputFilter[]{
                new InputFilter.AllCaps(),
                new InputFilter.LengthFilter(6)
        });

        String tvLabel = (displayName != null && !displayName.trim().isEmpty())
                ? displayName.trim()
                : host;
        int port = pairingPort > 0 ? pairingPort : TvProfile.DEFAULT_PAIRING_PORT;
        tvStatus.setText(context.getString(R.string.pairing_connecting, host, port));

        String tvId = (existingTvId != null && !existingTvId.isEmpty())
                ? existingTvId
                : UUID.randomUUID().toString();
        String certFileName = TvCertificateManager.certFileNameForTv(tvId);

        PairingClient pairingClient = new PairingClient(app.getCertificateManager());
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Handler mainHandler = new Handler(Looper.getMainLooper());

        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.pairing_title, tvLabel))
                .setView(view)
                .setCancelable(false)
                .setNegativeButton(R.string.pairing_cancel, (d, w) -> {
                    executor.execute(pairingClient::close);
                    executor.shutdown();
                })
                .setPositiveButton(R.string.pairing_submit, null)
                .create();

        dialog.setOnShowListener(d -> {
            Button submitBtn = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            submitBtn.setEnabled(false);

            Runnable submitAction = () -> {
                String pin = etPin.getText() != null
                        ? etPin.getText().toString().trim().toUpperCase(Locale.ROOT)
                        : "";
                if (!pin.matches("[0-9A-F]{6}")) {
                    tilPin.setError(context.getString(R.string.pairing_err_pin_format));
                    return;
                }
                tilPin.setError(null);
                tvError.setVisibility(View.GONE);
                submitBtn.setEnabled(false);
                layoutPin.setVisibility(View.GONE);
                layoutProgress.setVisibility(View.VISIBLE);
                tvStatus.setText(R.string.pairing_verifying);

                executor.execute(() -> {
                    try {
                        PairingClient.PairingStartResult result = pairingClient.submitPin(pin);
                        pairingClient.close();

                        TvProfile existing = existingTvId != null
                                ? app.getProfileStore().getTvById(existingTvId)
                                : null;
                        String finalName = (displayName != null && !displayName.trim().isEmpty())
                                ? displayName.trim()
                                : (result.serverName != null && !result.serverName.isEmpty()
                                        ? result.serverName
                                        : tvLabel);
                        boolean imeEnabled = existing == null || existing.isImeEnabled();
                        TvProfile saved = new TvProfile(
                                tvId,
                                finalName,
                                mdnsServiceName != null ? mdnsServiceName
                                        : (existing != null ? existing.getMdnsServiceName() : ""),
                                host,
                                port,
                                TvProfile.DEFAULT_REMOTE_PORT,
                                certFileName,
                                result.serverCertSha256,
                                imeEnabled,
                                System.currentTimeMillis());

                        app.getProfileStore().upsertTv(saved);
                        app.getProfileStore().setLastActiveTvId(saved.getId());

                        mainHandler.post(() -> {
                            if (dialog.isShowing()) {
                                dialog.dismiss();
                            }
                            executor.shutdown();
                            Toast.makeText(context,
                                    context.getString(R.string.pairing_success, saved.getName()),
                                    Toast.LENGTH_SHORT).show();
                            callback.onPaired(saved);
                        });
                    } catch (TvCertificateManager.InvalidPairingCodeException badPin) {
                        mainHandler.post(() -> {
                            layoutProgress.setVisibility(View.GONE);
                            layoutPin.setVisibility(View.VISIBLE);
                            submitBtn.setEnabled(true);
                            tilPin.setError(context.getString(R.string.pairing_err_pin_mismatch));
                        });
                    } catch (Exception e) {
                        mainHandler.post(() -> {
                            layoutProgress.setVisibility(View.GONE);
                            layoutPin.setVisibility(View.VISIBLE);
                            submitBtn.setEnabled(true);
                            tvError.setVisibility(View.VISIBLE);
                            tvError.setText(context.getString(
                                    R.string.pairing_err_connection,
                                    e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
                        });
                    }
                });
            };

            submitBtn.setOnClickListener(v -> submitAction.run());
            etPin.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE && submitBtn.isEnabled()) {
                    submitAction.run();
                    return true;
                }
                return false;
            });

            String clientName = "CastHub (" + Build.MODEL + ")";
            executor.execute(() -> {
                try {
                    pairingClient.startPairing(host, port, clientName, certFileName);
                    mainHandler.post(() -> {
                        if (!dialog.isShowing()) {
                            return;
                        }
                        layoutProgress.setVisibility(View.GONE);
                        layoutPin.setVisibility(View.VISIBLE);
                        submitBtn.setEnabled(true);
                        etPin.requestFocus();
                    });
                } catch (Exception e) {
                    pairingClient.close();
                    mainHandler.post(() -> {
                        if (!dialog.isShowing()) {
                            return;
                        }
                        layoutProgress.setVisibility(View.GONE);
                        tvError.setVisibility(View.VISIBLE);
                        tvError.setText(context.getString(
                                R.string.pairing_err_connection,
                                e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
                    });
                }
            });
        });

        dialog.show();
    }
}
