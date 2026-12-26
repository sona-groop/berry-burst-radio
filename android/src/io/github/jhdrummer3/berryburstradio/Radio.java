// Berry Burst Radio for Android: starts the core once per process, runs its timer on the main thread,
// passes announcements to whoever listens, and handles audio focus (calls, other apps) and unplugged
// headphones. The playback service keeps the process alive while a station plays.
// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.jhdrummer3.berryburstradio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.view.accessibility.AccessibilityManager;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

final class Radio {
  interface Listener {
    void onAnnounce(String text);
    void onStatus(JSONObject status);
  }

  private static Radio instance;
  private final Context app;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final List<Listener> listeners = new ArrayList<>();
  private final AudioManager audio;
  private AudioFocusRequest focusRequest;
  private boolean haveFocus, pausedForFocus, serviceOn;
  private TextToSpeech tts;
  private boolean ttsReady;
  String startError = "";
  JSONObject last = new JSONObject();

  static Radio get(Context c) {
    if (instance == null) instance = new Radio(c.getApplicationContext());
    return instance;
  }

  private Radio(Context c) {
    app = c;
    audio = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
    File data = new File(c.getFilesDir(), "Berry Burst Radio");
    File musicBase = c.getExternalFilesDir(Environment.DIRECTORY_MUSIC);
    if (musicBase == null) musicBase = new File(c.getFilesDir(), "Music");
    String country = Locale.getDefault().getCountry();
    startError = Native.start(data.getAbsolutePath(), musicBase.getAbsolutePath(), country == null ? "" : country);
    IntentFilter noisy = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    BroadcastReceiver r = new BroadcastReceiver() {
      @Override public void onReceive(Context ctx, Intent i) {
        if (last.optBoolean("active")) {
          Native.togglePlay();
          tickNow();
        }
      }
    };
    if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, noisy, Context.RECEIVER_NOT_EXPORTED);
    else c.registerReceiver(r, noisy);
    main.post(this::tickLoop);
  }

  void addListener(Listener l) {
    if (!listeners.contains(l)) listeners.add(l);
    l.onStatus(last);
  }

  void removeListener(Listener l) {
    listeners.remove(l);
  }

  // Run a command, then refresh at once so the screen and the announcement follow straight away.
  void command(Runnable r) {
    r.run();
    tickNow();
  }

  private void tickLoop() {
    tickNow();
    main.postDelayed(this::tickLoop, 250);
  }

  void tickNow() {
    String[] say = Native.tick();
    try {
      last = new JSONObject(Native.status());
    } catch (Exception e) {
      last = new JSONObject();
    }
    if (say.length > 0) {
      // TalkBack on and a screen open: TalkBack says it. Otherwise, with "Also speak announcements" on, the
      // phone's own voice says it (also with the screen off).
      boolean talkBack = talkBackOn();
      for (String s : say) {
        if (talkBack && !listeners.isEmpty()) {
          for (Listener l : new ArrayList<>(listeners)) l.onAnnounce(s);
        } else if (speakAloud()) {
          speak(s);
        }
      }
    }
    for (Listener l : new ArrayList<>(listeners)) l.onStatus(last);
    boolean active = last.optBoolean("active");
    if (active) {
      if (!haveFocus) requestFocus();
      if (!serviceOn) {
        serviceOn = true;
        Intent i = new Intent(app, RadioService.class);
        try {
          if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
          else app.startService(i);
        } catch (Exception e) {
          serviceOn = false;  // not allowed from the background now; tried again on the next tick
        }
      }
    } else if (!pausedForFocus && haveFocus) {
      abandonFocus();
    }
    RadioService.update(last);
    if (!active && serviceOn && !last.optBoolean("recording")) {
      serviceOn = false;
      RadioService.finish();
    }
  }

  boolean talkBackOn() {
    AccessibilityManager am = (AccessibilityManager) app.getSystemService(Context.ACCESSIBILITY_SERVICE);
    return am != null && am.isEnabled() && am.isTouchExplorationEnabled();
  }

  private boolean speakAloud() {
    try {
      return new JSONObject(Native.settings()).optBoolean("speakAloud");
    } catch (Exception e) {
      return false;
    }
  }

  void speak(String text) {
    if (tts == null) {
      tts = new TextToSpeech(app, status -> {
        ttsReady = status == TextToSpeech.SUCCESS;
        if (ttsReady) tts.speak(text, TextToSpeech.QUEUE_ADD, null, "bbr");
      });
      return;
    }
    if (ttsReady) tts.speak(text, TextToSpeech.QUEUE_ADD, null, "bbr");
  }

  private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
    if (change == AudioManager.AUDIOFOCUS_LOSS) {
      haveFocus = false;
      pausedForFocus = false;
      if (last.optBoolean("active")) Native.togglePlay();
    } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
      if (last.optBoolean("active")) {
        pausedForFocus = true;
        Native.togglePlay();
      }
    } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
      haveFocus = true;
      if (pausedForFocus) {
        pausedForFocus = false;
        if (!last.optBoolean("active")) Native.togglePlay();
      }
    }
    tickNow();
  };

  private void requestFocus() {
    int r;
    if (Build.VERSION.SDK_INT >= 26) {
      focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
          .setAudioAttributes(new AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_MEDIA)
              .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
          .setWillPauseWhenDucked(false)
          .setOnAudioFocusChangeListener(focusListener, main).build();
      r = audio.requestAudioFocus(focusRequest);
    } else {
      r = audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
    }
    haveFocus = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    if (!haveFocus) haveFocus = true;  // ask only once per play; the focus listener says when it changes
  }

  private void abandonFocus() {
    if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audio.abandonAudioFocusRequest(focusRequest);
    else audio.abandonAudioFocus(focusListener);
    haveFocus = false;
  }
}
