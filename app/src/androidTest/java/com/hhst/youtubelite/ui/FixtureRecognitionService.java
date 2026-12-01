package com.hhst.youtubelite.ui;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;

/** Standalone test-APK process; Android/Java only, with no target-APK runtime dependencies. */
public final class FixtureRecognitionService extends RecognitionService {
    public static final String QUERY = "fixture jazz search";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pending;

    @Override protected void onStartListening(Intent intent, Callback listener) {
        clearPending();
        try {
            listener.readyForSpeech(new Bundle());
        } catch (RemoteException cancelled) {
            return;
        }
        pending = () -> { pending = null; finish(listener); };
        handler.postDelayed(pending, 1500L);
    }

    @Override protected void onStopListening(Callback listener) { clearPending(); finish(listener); }
    @Override protected void onCancel(Callback listener) { clearPending(); }
    @Override public void onDestroy() { clearPending(); super.onDestroy(); }

    private void clearPending() {
        if (pending != null) handler.removeCallbacks(pending);
        pending = null;
    }

    private void finish(Callback listener) {
        try {
            listener.endOfSpeech();
            ArrayList<String> words = new ArrayList<>();
            words.add("  " + QUERY + "  ");
            Bundle result = new Bundle();
            result.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, words);
            listener.results(result);
        } catch (RemoteException cancelled) {
            // The client may have cancelled or left its window.
        }
    }
}
