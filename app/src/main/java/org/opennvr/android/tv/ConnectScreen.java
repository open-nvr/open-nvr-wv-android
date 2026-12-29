package org.opennvr.android.tv;

import android.app.AlertDialog;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.opennvr.android.MainActivity;
import org.opennvr.android.R;
import org.opennvr.android.TrustStore;

import java.text.DateFormat;

/** Server address and sign-in, on one screen: typing with a remote is slow enough. */
final class ConnectScreen extends Screen {
    private final String notice;
    private EditText address;
    private EditText username;
    private EditText password;
    private EditText code;
    private Button signIn;
    private TextView status;
    private boolean busy;

    ConnectScreen(TvActivity tv, String notice) {
        super(tv);
        this.notice = notice;
    }

    @Override
    View create() {
        LinearLayout form = Ui.column(tv);
        form.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Ui.dp(tv, 32);
        form.setPadding(pad, pad, pad, pad);

        ImageView logo = new ImageView(tv);
        logo.setImageResource(R.mipmap.ic_launcher);
        form.addView(logo, new LinearLayout.LayoutParams(Ui.dp(tv, 72), Ui.dp(tv, 72)));

        TextView title = Ui.text(tv, tv.getString(R.string.app_name), 26, R.color.text_on_bg);
        form.addView(title, Ui.margins(wrap(), 0, Ui.dp(tv, 8), 0, 0));
        form.addView(Ui.text(tv, "Sign in to your server", 16, R.color.text_muted),
                Ui.margins(wrap(), 0, Ui.dp(tv, 4), 0, Ui.dp(tv, 14)));

        String saved = tv.prefs.getString(TvActivity.KEY_SERVER, null);
        address = field("Server address, for example 192.168.1.50",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (saved != null) address.setText(saved.replaceFirst("^https://", ""));
        username = field("User name",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        password = field("Password",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        code = field("Authenticator code, if your account uses one", InputType.TYPE_CLASS_NUMBER);
        code.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        form.addView(address, fieldParams());
        form.addView(username, fieldParams());
        form.addView(password, fieldParams());
        form.addView(code, fieldParams());

        signIn = Ui.button(tv, "Sign in", v -> submit());
        signIn.setTextColor(tv.getColor(R.color.text_on_bg));
        form.addView(signIn, fieldParams());

        status = Ui.text(tv, notice == null ? "" : notice, 15, R.color.text_muted);
        status.setTextColor(0xFFF5A623);
        status.setGravity(Gravity.CENTER);
        form.addView(status, fieldParams());

        ScrollView scroll = new ScrollView(tv);
        scroll.setFillViewport(true);
        scroll.addView(form);
        (saved == null ? address : username).requestFocus();
        return scroll;
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams fieldParams() {
        return Ui.margins(new LinearLayout.LayoutParams(Ui.dp(tv, 460),
                LinearLayout.LayoutParams.WRAP_CONTENT), 0, Ui.dp(tv, 8), 0, 0);
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(tv);
        e.setHint(hint);
        e.setInputType(inputType);
        e.setMaxLines(1);
        e.setTextSize(17);
        e.setTextColor(tv.getColor(R.color.text_on_bg));
        e.setHintTextColor(tv.getColor(R.color.text_muted));
        e.setBackground(Ui.focusBackground(tv, tv.getColor(R.color.field_bg)));
        e.setPadding(Ui.dp(tv, 14), Ui.dp(tv, 11), Ui.dp(tv, 14), Ui.dp(tv, 11));
        // The keyboard must not take the whole screen: the form stays in view.
        e.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return e;
    }

    private void setBusy(boolean b, String message) {
        // The button stays enabled: disabling it would throw the remote's
        // focus to the top of the form.
        busy = b;
        if (message != null) status.setText(message);
    }

    private void submit() {
        if (busy) return;
        final String base = MainActivity.normalise(address.getText().toString());
        final String user = username.getText().toString().trim();
        final String pass = password.getText().toString();
        final String otp = code.getText().toString().trim();
        if (base == null) {
            status.setText(tv.getString(R.string.setup_bad_address));
            address.requestFocus();
            return;
        }
        if (user.isEmpty() || pass.isEmpty()) {
            status.setText("Enter your user name and password.");
            return;
        }
        setBusy(true, "Signing in…");
        final Api api = tv.api;
        api.setBase(base);
        api.run(() -> {
            // First something that needs no sign-in: a wrong address should
            // not cost one of the account's sign-in attempts.
            JSONObject health = api.health();
            if (!health.has("status")) throw new org.json.JSONException("not a server");
            api.login(user, pass, otp);
            return api.get(Api.PREFIX + "/auth/me");
        }, me -> {
            if (me.optBoolean("mfa_required") && !me.optBoolean("mfa_enabled")) {
                api.forgetTokens();
                setBusy(false, "Your account must set up two-step sign-in first. "
                        + "Do that once in the web interface or the phone app, then sign in here.");
                return;
            }
            tv.prefs.edit().putString(TvActivity.KEY_SERVER, base).apply();
            tv.restart(new HomeScreen(tv));
        }, this::failed);
    }

    private void failed(Exception e) {
        if (e instanceof Api.CertificateQuestion) {
            setBusy(false, "");
            askToTrust((Api.CertificateQuestion) e);
            return;
        }
        if (e instanceof Api.ApiException) {
            Api.ApiException a = (Api.ApiException) e;
            if ("session_conflict".equals(a.error)) {
                setBusy(false, "");
                askToTakeOver(a);
                return;
            }
            String text = a.getMessage();
            if (a.detail.has("remaining_attempts")) {
                text += " (" + a.detail.optInt("remaining_attempts") + " attempts left)";
            }
            if ("account_locked".equals(a.error) && a.detail.has("retry_after_seconds")) {
                int minutes = (a.detail.optInt("retry_after_seconds") + 59) / 60;
                text += " Try again in " + minutes + (minutes == 1 ? " minute." : " minutes.");
            }
            if (text.toLowerCase(java.util.Locale.ROOT).contains("mfa")) {
                text = "Enter the code from your authenticator app and sign in again.";
                code.requestFocus();
            }
            setBusy(false, text);
            return;
        }
        setBusy(false, Api.describe(e));
    }

    /** The same question the phone app asks, and the same stored answer. */
    private void askToTrust(final Api.CertificateQuestion q) {
        final String fingerprint = TrustStore.fingerprint(q.certificate);
        if (fingerprint == null) {
            status.setText(tv.getString(R.string.setup_not_trusted));
            return;
        }
        boolean changed = tv.trust.hasPins(q.host);
        String details = tv.getString(R.string.trust_details,
                q.certificate.getSubjectX500Principal().getName(),
                q.certificate.getIssuerX500Principal().getName(),
                DateFormat.getDateInstance(DateFormat.MEDIUM).format(q.certificate.getNotAfter()),
                TrustStore.display(fingerprint));
        new AlertDialog.Builder(tv)
                .setTitle(changed ? R.string.trust_title_changed : R.string.trust_title_new)
                .setMessage(tv.getString(changed ? R.string.trust_text_changed : R.string.trust_text_new,
                        q.host) + "\n\n" + details)
                .setPositiveButton(changed ? R.string.trust_accept_changed : R.string.trust_accept,
                        (d, w) -> {
                            tv.trust.trust(q.host, fingerprint);
                            submit();
                        })
                .setNegativeButton(R.string.cancel,
                        (d, w) -> status.setText(tv.getString(R.string.setup_not_trusted)))
                .show();
    }

    /** The site allows one session per account and this account is in use elsewhere. */
    private void askToTakeOver(final Api.ApiException a) {
        StringBuilder where = new StringBuilder();
        JSONArray sessions = a.detail.optJSONArray("sessions");
        if (sessions != null) {
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject s = sessions.optJSONObject(i);
                if (s == null) continue;
                where.append("\n• ").append(s.optString("device", "Another device"));
                if (!s.optString("ip").isEmpty()) where.append(" (").append(s.optString("ip")).append(")");
            }
        }
        final String ticket = a.detail.optString("takeover_token");
        final String base = MainActivity.normalise(address.getText().toString());
        new AlertDialog.Builder(tv)
                .setTitle("Already signed in elsewhere")
                .setMessage("This account is signed in on:" + where
                        + "\n\nSigning in here signs it out there.")
                .setPositiveButton("Sign in here", (d, w) -> {
                    setBusy(true, "Signing in…");
                    tv.api.run(() -> {
                        tv.api.takeOver(ticket);
                        return true;
                    }, ok -> {
                        tv.prefs.edit().putString(TvActivity.KEY_SERVER, base).apply();
                        tv.restart(new HomeScreen(tv));
                    }, this::failed);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }
}
