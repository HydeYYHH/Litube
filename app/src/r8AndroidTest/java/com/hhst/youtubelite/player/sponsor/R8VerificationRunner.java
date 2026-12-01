package com.hhst.youtubelite.player.sponsor;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import androidx.annotation.Keep;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hhst.youtubelite.App;
import com.hhst.youtubelite.cast.CastRelayMinifiedAndroidTest;
import com.hhst.youtubelite.diagnostics.PlaybackStartupMinifiedAndroidTest;
import com.hhst.youtubelite.notifications.NotificationsUiMinifiedAndroidTest;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.KeyStore;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.internal.TextListener;
import org.junit.runner.JUnitCore;
import org.junit.runner.Result;

public final class R8VerificationRunner extends Instrumentation {
    private Bundle arguments;
    private volatile NotificationFixture notificationFixture;

    private boolean notificationFixtureRequested() {
        return arguments != null && "1".equals(arguments.getString("network")) &&
                "1".equals(arguments.getString("minifiedNotificationsNonEmpty"));
    }

    @Override public void callApplicationOnCreate(Application app) {
        if (!notificationFixtureRequested()) {
            super.callApplicationOnCreate(app);
            return;
        }
        try {
            notificationFixture = NotificationFixture.install(app, arguments);
            super.callApplicationOnCreate(app);
        } catch (Throwable failure) {
            if (notificationFixture != null) notificationFixture.restore();
            String stage = failure instanceof NotificationSetupFailure ? ((NotificationSetupFailure) failure).stage : "application";
            String type = failure instanceof NotificationSetupFailure ? ((NotificationSetupFailure) failure).type : failure.getClass().getSimpleName();
            Bundle diagnostic = new Bundle();
            diagnostic.putString("notificationFixtureFailureStage", stage);
            diagnostic.putString("notificationFixtureFailureType", type);
            try { sendStatus(0, diagnostic); } catch (Throwable ignored) { }
            throw new IllegalStateException("notification_fixture_application_start_failed:" + stage + ":" + type);
        }
    }

    private static final class NotificationSetupFailure extends IllegalStateException {
        final String stage;
        final String type;

        NotificationSetupFailure(String stage, Throwable failure) {
            super("notification_fixture_setup_failed:" + stage + ":" + failure.getClass().getSimpleName());
            this.stage = stage;
            this.type = failure.getClass().getSimpleName();
        }
    }

    public String[] notificationExpectedMessages() {
        NotificationFixture current = notificationFixture;
        if (current == null) throw new IllegalStateException("notification_fixture_missing");
        return current.messages.clone();
    }

    public boolean notificationFixtureAccountIndexMatches() {
        return notificationFixture != null && notificationFixture.accountIndexMatches;
    }

    // Preserve the Objects overloads required by the shared desugared runtime.
    @Keep public static Object requireNonNull(Object value, String message) {
        return Objects.requireNonNull(value, message);
    }

    @Keep public static Object requireNonNull(Object value) {
        return Objects.requireNonNull(value);
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments == null ? new Bundle() : arguments;
        InstrumentationRegistry.registerInstance(this, this.arguments);
        start();
    }

    @Override public void onStart() {
        Bundle summary = new Bundle();
        if ("1".equals(arguments.getString("network")) &&
                "1".equals(arguments.getString("prepareNotificationFixture")) &&
                !"1".equals(arguments.getString("minifiedNotificationsNonEmpty"))) {
            String stage = "prepare_directory";
            try {
                File directory = getTargetContext().getExternalFilesDir(null);
                if (directory == null || !directory.isDirectory())
                    throw new IllegalStateException("notification_fixture_directory_unavailable");
                stage = "prepare_create";
                File input = new File(directory, "msc-readonly-session-input.json");
                if (!input.createNewFile()) throw new IllegalStateException("notification_fixture_input_already_exists");
                summary.putBoolean("notificationFixtureInputReady", true);
                finish(Activity.RESULT_OK, summary);
            } catch (Throwable failure) {
                summary.putBoolean("notificationFixtureInputReady", false);
                summary.putString("notificationFixtureFailureStage", stage);
                summary.putString("notificationFixtureFailureType", failure.getClass().getSimpleName());
                finish(Activity.RESULT_CANCELED, summary);
            }
            return;
        }
        int resultCode = Activity.RESULT_CANCELED;
        try {
            if ("1".equals(arguments.getString("minifiedStartupPerf")) || notificationFixtureRequested()) {
                // start() can run before App.onCreate(); observe only after main-thread startup.
                waitForIdleSync();
                if (!(getTargetContext().getApplicationContext() instanceof App)) {
                    throw new IllegalStateException("Playback profiling requires the production application");
                }
            }
            String[] names = arguments.getString("class", SponsorBlockMinifiedAndroidTest.class.getName()).split(",");
            Class<?>[] classes = new Class<?>[names.length];
            for (int i = 0; i < names.length; i++) {
                if (names[i].equals("com.hhst.youtubelite.notifications.NotificationsUiMinifiedAndroidTest")) {
                    classes[i] = NotificationsUiMinifiedAndroidTest.class;
                } else if (names[i].equals("com.hhst.youtubelite.diagnostics.PlaybackStartupMinifiedAndroidTest")) {
                    classes[i] = PlaybackStartupMinifiedAndroidTest.class;
                } else if (names[i].equals("com.hhst.youtubelite.cast.CastRelayMinifiedAndroidTest")) {
                    classes[i] = CastRelayMinifiedAndroidTest.class;
                } else classes[i] = getContext().getClassLoader().loadClass(names[i]);
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            JUnitCore core = new JUnitCore();
            core.addListener(new TextListener(new PrintStream(output, true, "UTF-8")));
            Result result = core.run(classes);
            summary.putString("stream", "\n" + output.toString("UTF-8"));
            int skipped = result.getIgnoreCount() + result.getAssumptionFailureCount();
            summary.putInt("skipped", skipped);
            resultCode = result.wasSuccessful() && result.getRunCount() > 0 && skipped == 0
                    ? Activity.RESULT_OK : Activity.RESULT_CANCELED;
        } catch (Throwable failure) {
            summary.putString("stream", "\nR8 verification runner failed: " + failure.getClass().getSimpleName() + "\n");
        } finally {
            NotificationFixture current = notificationFixture;
            if (current != null) {
                current.restore();
                summary.putBoolean("notificationOriginalPrefsRestored", current.prefsRestored);
                summary.putBoolean("notificationFixtureAliasCleared", current.aliasCleared);
                summary.putBoolean("notificationFixtureInputsCleared", current.inputsCleared);
                if (!current.prefsRestored || !current.aliasCleared || !current.inputsCleared) resultCode = Activity.RESULT_CANCELED;
            }
        }
        finish(resultCode, summary);
    }

    /** Test-only storage setup; the production application still validates the account on startup. */
    private static final class NotificationFixture {
        private static final String ALIAS = "media-auth-v1";
        private static final String[] KEYS = {"auth:web_cookies", "auth:account_index", "auth:account_id", "auth:anonymous_mode"};
        private final SharedPreferences prefs;
        private final File report;
        private final File[] inputs;
        private final Map<String, ?> original;
        private String[] messages;
        private boolean accountIndexMatches;
        private boolean createdAlias;
        private boolean prefsRestored;
        private boolean aliasCleared;
        private boolean inputsCleared;

        private NotificationFixture(Context context) {
            prefs = context.getSharedPreferences("media-auth", Context.MODE_PRIVATE);
            report = new File(context.getFilesDir(), "device-evidence/minified-notifications-ui.json");
            File external = context.getExternalFilesDir(null);
            inputs = new File[] {new File(context.getFilesDir(), "msc-readonly-session-input.json"),
                    external == null ? null : new File(external, "msc-readonly-session-input.json")};
            original = new LinkedHashMap<>(prefs.getAll());
        }

        static NotificationFixture install(Context context, Bundle args) throws Exception {
            NotificationFixture fixture = null;
            String stage = "storage";
            try {
                fixture = new NotificationFixture(context);
                JSONObject data;
                try {
                    stage = "input_path";
                    File input = readableInput(fixture.inputs[0]) ? fixture.inputs[0] : fixture.inputs[1];
                    if (!readableInput(input) || input.length() < 1 || input.length() > 262_144L)
                        throw new IllegalStateException("notification_fixture_input_required");
                    stage = "read";
                    String encoded = new String(Files.readAllBytes(input.toPath()), StandardCharsets.UTF_8);
                    stage = "decode";
                    data = new JSONObject(encoded);
                } finally {
                    fixture.inputsCleared = fixture.clearInputs();
                    if (!fixture.inputsCleared) {
                        stage = "input_cleanup";
                        throw new IllegalStateException("notification_fixture_input_cleanup_failed");
                    }
                }
                stage = "scope";
                String cookies = data.getString("cookies");
                int index = data.getInt("accountIndex");
                if (cookies.isEmpty() || index < 0 || index > 100) throw new IllegalStateException("notification_fixture_invalid");
                fixture.accountIndexMatches = index == Integer.parseInt(args.getString("notificationsAccountIndex", "1"));
                if (!fixture.accountIndexMatches) throw new IllegalStateException("notification_fixture_account_mismatch");
                stage = "messages";
                JSONArray values = data.getJSONArray("expectedMessages");
                LinkedHashSet<String> messages = new LinkedHashSet<>();
                for (int i = 0; i < values.length(); i++) {
                    String value = values.getString(i);
                    if (value.trim().isEmpty() || value.length() > 8_192) throw new IllegalStateException("notification_fixture_invalid_messages");
                    messages.add(value);
                }
                if (messages.size() < 2 || messages.size() > 50) throw new IllegalStateException("notification_fixture_requires_two_messages");
                fixture.messages = messages.toArray(new String[0]);
                stage = "key";
                KeyStore store = KeyStore.getInstance("AndroidKeyStore");
                store.load(null);
                SecretKey key;
                if (store.containsAlias(ALIAS)) key = ((KeyStore.SecretKeyEntry) store.getEntry(ALIAS, null)).getSecretKey();
                else {
                    fixture.createdAlias = true;
                    KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                    generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setKeySize(256).build());
                    key = generator.generateKey();
                }
                stage = "seal";
                String sealedCookies = seal(cookies, key);
                String sealedIndex = seal(Integer.toString(index), key);
                stage = "write";
                if (!fixture.prefs.edit().putString(KEYS[0], sealedCookies).putString(KEYS[1], sealedIndex)
                        .remove(KEYS[2]).remove(KEYS[3]).commit()) throw new IllegalStateException("notification_fixture_write_failed");
                return fixture;
            } catch (Throwable failure) {
                if (fixture != null) fixture.restore();
                throw new NotificationSetupFailure(stage, failure);
            }
        }

        private static String seal(String value, SecretKey key) throws Exception {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] ciphertext = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] iv = cipher.getIV();
            byte[] sealed = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, sealed, 0, iv.length);
            System.arraycopy(ciphertext, 0, sealed, iv.length, ciphertext.length);
            return "v1:" + Base64.encodeToString(sealed, Base64.NO_WRAP);
        }

        private static boolean readableInput(File input) {
            return input != null && Files.isRegularFile(input.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    Files.isReadable(input.toPath());
        }

        private boolean clearInputs() {
            boolean cleared = true;
            for (File input : inputs) {
                if (input == null) continue;
                try {
                    Files.deleteIfExists(input.toPath());
                    if (Files.exists(input.toPath(), LinkOption.NOFOLLOW_LINKS)) cleared = false;
                } catch (Throwable ignored) { cleared = false; }
            }
            return cleared;
        }

        @SuppressWarnings("unchecked")
        synchronized void restore() {
            try {
                SharedPreferences.Editor editor = prefs.edit().clear();
                for (Map.Entry<String, ?> entry : original.entrySet()) {
                    String key = entry.getKey();
                    Object value = entry.getValue();
                    if (value instanceof String) editor.putString(key, (String) value);
                    else if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
                    else if (value instanceof Integer) editor.putInt(key, (Integer) value);
                    else if (value instanceof Long) editor.putLong(key, (Long) value);
                    else if (value instanceof Float) editor.putFloat(key, (Float) value);
                    else if (value instanceof Set) editor.putStringSet(key, (Set<String>) value);
                    else throw new IllegalStateException("notification_fixture_original_type_invalid");
                }
                prefsRestored = editor.commit() && original.equals(prefs.getAll());
            } catch (Throwable ignored) { prefsRestored = false; }
            try {
                if (createdAlias) {
                    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
                    store.load(null);
                    store.deleteEntry(ALIAS);
                    aliasCleared = !store.containsAlias(ALIAS);
                } else aliasCleared = true;
            } catch (Throwable ignored) { aliasCleared = false; }
            inputsCleared = clearInputs();
            try {
                JSONObject output = report.isFile() ? new JSONObject(new String(Files.readAllBytes(report.toPath()), StandardCharsets.UTF_8)) : new JSONObject();
                output.put("originalPrefsRestored", prefsRestored).put("fixtureCreatedAlias", createdAlias)
                        .put("createdAliasCleared", aliasCleared).put("fixtureInputsCleared", inputsCleared);
                report.getParentFile().mkdirs();
                Files.write(report.toPath(), output.toString(2).getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) { /* The instrumentation summary still carries cleanup status. */ }
        }
    }
}
