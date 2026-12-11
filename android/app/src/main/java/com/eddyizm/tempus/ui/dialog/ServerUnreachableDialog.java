package com.eddyizm.tempus.ui.dialog;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;
import androidx.media3.common.util.UnstableApi;

import com.eddyizm.tempus.R;
import com.eddyizm.tempus.databinding.DialogServerUnreachableBinding;
import com.eddyizm.tempus.homemusic.ForcedOffline;
import com.eddyizm.tempus.homemusic.HomeServerStatus;
import com.eddyizm.tempus.homemusic.HubConfig;
import com.eddyizm.tempus.ui.activity.MainActivity;
import com.eddyizm.tempus.util.Preferences;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

@OptIn(markerClass = UnstableApi.class)
public class ServerUnreachableDialog extends DialogFragment {
    private static final int OFFLINE_1H = 1;
    private static final int OFFLINE_2H = 2;
    private static final int OFFLINE_3H = 3;
    private static final int OFFLINE_CUSTOM = 4;

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        DialogServerUnreachableBinding bind = DialogServerUnreachableBinding.inflate(getLayoutInflater());
        boolean homeMusic = HubConfig.isEnabled();

        AlertDialog popup = new MaterialAlertDialogBuilder(getActivity()).setView(bind.getRoot())
                .setTitle(R.string.server_unreachable_dialog_title)
                .setPositiveButton(homeMusic ? R.string.homemusic_retry : R.string.server_unreachable_dialog_positive_button, null)
                .setNeutralButton(R.string.server_unreachable_dialog_neutral_button, null)
                .setNegativeButton(homeMusic ? R.string.homemusic_unreachable_offline : R.string.server_unreachable_dialog_negative_button,
                        (dialog, id) -> dialog.cancel())
                .create();

        popup.setCanceledOnTouchOutside(false);
        popup.setCancelable(false);

        return popup;
    }


    @Override
    public void onStart() {
        super.onStart();

        setButtonAction();
    }

    private void setButtonAction() {
        AlertDialog alertDialog = (AlertDialog) Objects.requireNonNull(getDialog());

        alertDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            MainActivity activity = (MainActivity) getActivity();
            if (activity != null) activity.quit();
            alertDialog.dismiss();
        });

        if (HubConfig.isEnabled()) {
            alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                MainActivity activity = (MainActivity) getActivity();
                if (activity != null) HomeServerStatus.retryNow(activity);
                alertDialog.dismiss();
            });
            alertDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(this::showOfflineMenu);
        } else {
            alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                Preferences.setServerUnreachableDatetime();
                alertDialog.dismiss();
            });
        }
    }

    private void showOfflineMenu(View anchor) {
        MainActivity activity = (MainActivity) getActivity();
        if (activity == null) return;

        PopupMenu menu = new PopupMenu(requireContext(), anchor);
        menu.getMenu().add(0, OFFLINE_1H, 0, R.string.homemusic_offline_1h);
        menu.getMenu().add(0, OFFLINE_2H, 1, R.string.homemusic_offline_2h);
        menu.getMenu().add(0, OFFLINE_3H, 2, R.string.homemusic_offline_3h);
        menu.getMenu().add(0, OFFLINE_CUSTOM, 3, R.string.homemusic_offline_custom);
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case OFFLINE_1H:
                    HomeServerStatus.enableForcedOffline(activity, TimeUnit.HOURS.toMillis(1));
                    return true;
                case OFFLINE_2H:
                    HomeServerStatus.enableForcedOffline(activity, TimeUnit.HOURS.toMillis(2));
                    return true;
                case OFFLINE_3H:
                    HomeServerStatus.enableForcedOffline(activity, TimeUnit.HOURS.toMillis(3));
                    return true;
                case OFFLINE_CUSTOM:
                    showCustomOffline(activity);
                    return true;
                default:
                    return false;
            }
        });
        menu.show();
    }

    // A number of minutes or hours, typed in; out of bounds it stays open with the error under the field.
    private void showCustomOffline(MainActivity activity) {
        Context context = requireContext();
        int padding = (int) (24 * context.getResources().getDisplayMetrics().density);

        EditText value = new EditText(context);
        value.setInputType(InputType.TYPE_CLASS_NUMBER);
        value.setText("1");
        value.setSelectAllOnFocus(true);

        RadioButton minutes = new RadioButton(context);
        minutes.setId(View.generateViewId());
        minutes.setText(R.string.homemusic_offline_minutes);
        RadioButton hours = new RadioButton(context);
        hours.setId(View.generateViewId());
        hours.setText(R.string.homemusic_offline_hours);
        RadioGroup unit = new RadioGroup(context);
        unit.addView(hours);
        unit.addView(minutes);
        unit.check(hours.getId());

        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(padding, padding / 2, padding, 0);
        box.addView(value);
        box.addView(unit);

        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.homemusic_offline_custom_title)
                .setView(box)
                .setPositiveButton(R.string.homemusic_offline_enable, null)
                .setNegativeButton(R.string.homemusic_offline_back, null)
                .create();
        dialog.show();

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            boolean inHours = unit.getCheckedRadioButtonId() == hours.getId();
            long durationMs = ForcedOffline.parse(value.getText().toString(), inHours);
            if (durationMs == 0L) {
                value.setError(context.getString(R.string.homemusic_offline_custom_bad,
                        inHours ? ForcedOffline.MAX_HOURS : ForcedOffline.MAX_MINUTES));
                return;
            }
            dialog.dismiss();
            HomeServerStatus.enableForcedOffline(activity, durationMs);
        });
    }
}
