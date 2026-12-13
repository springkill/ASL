package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Edits the account that an environment's Linux launches use unless they name one. */
final class GuestDefaultUser {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> new Thread(r, "GuestDefaultUser"));

    static void show(Activity activity, GuestEnvironmentCatalog.Entry entry) {
        final String title = entry.label(activity);
        final var loading = UiDialogs.builder(activity).setTitle(title).setMessage(R.string.guest_loading)
                .setNegativeButton(android.R.string.cancel, null).show();
        final var context = activity.getApplicationContext();
        IO.execute(() -> {
            String current = null, failure = null;
            try { current = new GuestLaunchSettings(context, GuestLaunchSettings.scope(context, entry)).user(); }
            catch (Exception error) { failure = ShellAccess.usefulMessage(error); }
            final String loaded = current, error = failure;
            activity.runOnUiThread(() -> {
                if (!loading.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                if (error != null) { loading.setMessage(error); return; }
                loading.dismiss();
                edit(activity, entry, title, loaded);
            });
        });
    }

    private static void edit(Activity activity, GuestEnvironmentCatalog.Entry entry, String title, String current) {
        final var ui = new DesktopUiFactory(activity);
        final var form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12));
        final var detail = new TextView(activity);
        detail.setText(R.string.guest_default_user_detail);
        final var user = new EditText(activity);
        user.setSingleLine(true);
        user.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        user.setHint(R.string.guest_default_user_hint);
        user.setText(current);
        form.addView(detail);
        form.addView(user);
        final AlertDialog dialog = UiDialogs.builder(activity).setTitle(title).setView(form)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null).create();
        final var context = activity.getApplicationContext();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            final String value = user.getText().toString().trim();
            if (!GuestLaunchSettings.validUser(value)) {
                user.setError(activity.getString(R.string.linux_install_user_invalid));
                return;
            }
            view.setEnabled(false);
            IO.execute(() -> {
                String failure = null;
                try { new GuestLaunchSettings(context, GuestLaunchSettings.scope(context, entry)).user(value); }
                catch (GuestLaunchSettings.MissingUser missing) {
                    failure = activity.getString(R.string.guest_default_user_missing, missing.user);
                } catch (Exception error) { failure = ShellAccess.usefulMessage(error); }
                final String error = failure;
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    view.setEnabled(true);
                    if (error != null) user.setError(error);
                    else dialog.dismiss();
                });
            });
        }));
        dialog.show();
    }

    private GuestDefaultUser() { }
}
