package com.eddyizm.tempus.ui.dialog;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;

import com.eddyizm.tempus.R;
import com.eddyizm.tempus.databinding.DialogGithubTempoUpdateBinding;
import com.eddyizm.tempus.github.models.Assets;
import com.eddyizm.tempus.github.models.LatestRelease;
import com.eddyizm.tempus.github.utils.ReleaseDownloader;
import com.eddyizm.tempus.github.utils.ReleaseInstaller;
import com.eddyizm.tempus.github.utils.UpdateUtil;
import com.eddyizm.tempus.homemusic.HomeMusic;
import com.eddyizm.tempus.util.Preferences;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.File;
import java.util.Locale;
import java.util.Objects;

public class GithubTempoUpdateDialog extends DialogFragment {
    private final LatestRelease latestRelease;

    public GithubTempoUpdateDialog(LatestRelease latestRelease) {
        this.latestRelease = latestRelease;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        DialogGithubTempoUpdateBinding bind = DialogGithubTempoUpdateBinding.inflate(getLayoutInflater());

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireActivity())
                .setView(bind.getRoot())
                .setTitle(R.string.github_update_dialog_title)
                .setPositiveButton(R.string.github_update_dialog_positive_button, (dialog, id) -> { })
                .setNegativeButton(R.string.github_update_dialog_negative_button, (dialog, id) -> { })
                .setNeutralButton(R.string.github_update_dialog_neutral_button, (dialog, id) -> { });

        return builder.create();
    }

    @Override
    public void onStart() {
        super.onStart();

        setButtonAction();
    }

    private void setButtonAction() {
        AlertDialog alertDialog = (AlertDialog) Objects.requireNonNull(getDialog());

        alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Activity activity = requireActivity();
            Objects.requireNonNull(getDialog()).dismiss();
            Assets asset = UpdateUtil.selectApkAsset(latestRelease);
            if (asset == null || asset.getBrowserDownloadUrl() == null
                    || asset.getBrowserDownloadUrl().trim().isEmpty()) {
                Toast.makeText(activity, R.string.github_update_no_asset, Toast.LENGTH_LONG).show();
                return;
            }
            downloadAsset(activity, asset);
        });

        alertDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            Preferences.setTempusUpdateReminder();
            Objects.requireNonNull(getDialog()).dismiss();
        });

        alertDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            openLink(getString(R.string.support_url));
            Objects.requireNonNull(getDialog()).dismiss();
        });
    }

    private void downloadAsset(Activity activity, Assets asset) {
        Context context = activity.getApplicationContext();
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_hub_update_progress, null);
        LinearProgressIndicator progress = view.findViewById(R.id.hub_update_progress);
        TextView label = view.findViewById(R.id.hub_update_progress_text);
        AlertDialog progressDialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.github_update_downloading)
                .setView(view)
                .setCancelable(false)
                .show();

        HomeMusic.io.execute(() -> {
            try {
                File file = ReleaseDownloader.download(context, asset, (done, total) ->
                        HomeMusic.main.post(() -> {
                            if (!progressDialog.isShowing()) return;
                            if (total > 0) {
                                progress.setIndeterminate(false);
                                progress.setProgressCompat((int) (done * 100 / total), true);
                                label.setText(String.format(Locale.ROOT, "%.1f / %.1f MB",
                                        done / 1048576.0, total / 1048576.0));
                            } else {
                                label.setText(String.format(Locale.ROOT, "%.1f MB", done / 1048576.0));
                            }
                        }));
                HomeMusic.main.post(() -> {
                    if (progressDialog.isShowing()) progressDialog.dismiss();
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    ReleaseInstaller.install(activity, file);
                });
            } catch (Exception e) {
                HomeMusic.main.post(() -> {
                    if (progressDialog.isShowing()) progressDialog.dismiss();
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    Toast.makeText(activity,
                            activity.getString(R.string.github_update_download_failed,
                                    e.getMessage() != null ? e.getMessage() : ""),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void openLink(String link) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(link));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }
}