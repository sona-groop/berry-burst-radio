// Berry Burst Radio for Android: the screens. Standard Android controls only, each with a spoken name, so
// TalkBack reads everything; announcements from the core (song changes, connecting...) are spoken too.
// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.jhdrummer3.berryburstradio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity implements Radio.Listener {
  private Radio radio;
  private LinearLayout root;
  private LinearLayout content;
  private TextView miniBar;
  private final ArrayDeque<Runnable> backStack = new ArrayDeque<>();
  private Runnable current;
  private int screenToken;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();

  // Now Playing views (only while the home screen shows)
  private TextView npStation, npTitle, npInfo, npRecording;
  private Button btnPlay, btnFavorite, btnRecord, btnMute;
  private SeekBar volume;
  private boolean settingVolume;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    setVolumeControlStream(AudioManager.STREAM_MUSIC);
    radio = Radio.get(this);
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    miniBar = new TextView(this);
    miniBar.setPadding(dp(12), dp(8), dp(12), dp(8));
    miniBar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
    miniBar.setOnClickListener(v -> go(this::showHome));
    root.addView(miniBar);
    content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
    setContentView(root);
    // Testing aid, off unless turned on from a computer (adb shell setprop log.tag.BBRA11y DEBUG): logs what
    // TalkBack focuses and announces, so screen reader use can be checked without listening.
    if (android.util.Log.isLoggable("BBRA11y", android.util.Log.DEBUG)) {
      root.setAccessibilityDelegate(new View.AccessibilityDelegate() {
        @Override public boolean onRequestSendAccessibilityEvent(ViewGroup host, View child,
            android.view.accessibility.AccessibilityEvent e) {
          int t = e.getEventType();
          if (t == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
              || t == android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT) {
            View src = findSource(host, e);
            AccessibilityNodeInfo n = AccessibilityNodeInfo.obtain();
            (src != null ? src : child).onInitializeAccessibilityNodeInfo(n);
            String role = e.getClassName() == null ? "" : e.getClassName().toString().replaceAll(".*\\.", "");
            String extra = (Build.VERSION.SDK_INT >= 28 && n.isHeading() ? " heading" : "")
                + (n.isCheckable() ? (n.isChecked() ? " checked" : " not checked") : "")
                + (src != null ? labelOf(src) : "");
            android.util.Log.d("BBRA11y", (t == android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT
                ? "ANNOUNCE " : "FOCUS " + role + extra + ": ") + e.getText()
                + (e.getContentDescription() != null ? " desc=" + e.getContentDescription() : ""));
          }
          return super.onRequestSendAccessibilityEvent(host, child, e);
        }
      });
    }
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 1);
    }
    current = this::showHome;
    showHome();
    if (!radio.startError.isEmpty()) message("Berry Burst Radio couldn't start", radio.startError);
  }

  @Override protected void onResume() {
    super.onResume();
    radio.addListener(this);
  }

  @Override protected void onPause() {
    radio.removeListener(this);
    super.onPause();
  }

  @Override public void onBackPressed() {
    if (backStack.isEmpty()) {
      super.onBackPressed();
      return;
    }
    current = backStack.pop();
    current.run();
  }

  // Media keys on a keyboard or headset while the app is open.
  @Override public boolean onKeyDown(int code, KeyEvent e) {
    switch (code) {
      case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_HEADSETHOOK:
        radio.command(Native::togglePlay); return true;
      case KeyEvent.KEYCODE_MEDIA_STOP: radio.command(Native::stop); return true;
      case KeyEvent.KEYCODE_MEDIA_NEXT: radio.command(() -> Native.nextFavorite(1)); return true;
      case KeyEvent.KEYCODE_MEDIA_PREVIOUS: radio.command(() -> Native.nextFavorite(-1)); return true;
      default: return super.onKeyDown(code, e);
    }
  }

  private void go(Runnable screen) {
    if (current != null) backStack.push(current);
    current = screen;
    screen.run();
  }

  // ---- announcements and status ----------------------------------------------------------------------
  @Override public void onAnnounce(String text) {
    if (radio.talkBackOn()) {
      root.announceForAccessibility(text);
      if (android.util.Log.isLoggable("BBRA11y", android.util.Log.DEBUG)) android.util.Log.d("BBRA11y", "ANNOUNCE " + text);
    }
  }

  @Override public void onStatus(JSONObject s) {
    String station = s.optString("station");
    String title = s.optString("title");
    String state = s.optString("state");
    String mini = station.isEmpty() ? "Nothing playing" : station + ". " + (title.isEmpty() ? state : title);
    if (!mini.contentEquals(miniBar.getText())) {
      miniBar.setText(mini);
      miniBar.setContentDescription("Now playing: " + mini + ". Double-tap for Now Playing.");
    }
    if (npStation == null) return;
    setIfChanged(npStation, station.isEmpty() ? "No station yet. Choose one below." : station);
    setIfChanged(npTitle, title.isEmpty() ? "" : "Playing: " + title);
    String info = s.optString("message");
    if (info.isEmpty()) info = state + (s.optString("info").isEmpty() ? "" : ", " + s.optString("info"));
    setIfChanged(npInfo, info + ". Radio: " + s.optString("profile"));
    setIfChanged(npRecording, s.optString("recordingText"));
    boolean active = s.optBoolean("active");
    String play;
    if (active) play = "Pause";
    else if (station.isEmpty() && s.optBoolean("canResume")) play = "Resume last station";
    else play = "Play";
    setIfChanged(btnPlay, play);
    setIfChanged(btnFavorite, s.optBoolean("favorite") ? "Remove from Favorites" : "Add to Favorites");
    setIfChanged(btnRecord, s.optBoolean("recording") ? "Stop Recording" : "Record");
    setIfChanged(btnMute, s.optBoolean("muted") ? "Unmute" : "Mute");
    int v = (int) Math.round(s.optDouble("volume", 0.8) * 100);
    if (volume.getProgress() != v && !volume.isPressed()) {
      settingVolume = true;
      volume.setProgress(v);
      settingVolume = false;
    }
  }

  // The view an accessibility event came from (testing aid): the one under host with the same text and class.
  private static View findSource(View v, android.view.accessibility.AccessibilityEvent e) {
    if (v instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) v;
      for (int i = 0; i < g.getChildCount(); ++i) {
        View r = findSource(g.getChildAt(i), e);
        if (r != null) return r;
      }
      return null;
    }
    if (!v.isAccessibilityFocused()) return null;
    return v;
  }

  // The text of the label that names this control (testing aid), or "".
  private static String labelOf(View v) {
    if (v.getId() == View.NO_ID || !(v.getParent() instanceof ViewGroup)) return "";
    ViewGroup p = (ViewGroup) v.getParent();
    for (int i = 0; i < p.getChildCount(); ++i) {
      View c = p.getChildAt(i);
      if (c instanceof TextView && c.getLabelFor() == v.getId()) return " labelled by: " + ((TextView) c).getText();
    }
    return "";
  }

  private static void setIfChanged(TextView t, String text) {
    if (t != null && !text.contentEquals(t.getText())) t.setText(text);
  }

  // ---- building blocks --------------------------------------------------------------------------------
  private int dp(int v) {
    return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
  }

  private LinearLayout page(String title, boolean scroll) {
    ++screenToken;
    npStation = null;
    content.removeAllViews();
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(dp(12), dp(4), dp(12), dp(12));
    l.addView(heading(title, 24));
    if (scroll) {
      ScrollView sv = new ScrollView(this);
      sv.addView(l);
      content.addView(sv, new LinearLayout.LayoutParams(-1, -1));
    } else {
      content.addView(l, new LinearLayout.LayoutParams(-1, -1));
    }
    setTitle(title);
    View title0 = l.getChildAt(0);
    title0.postDelayed(() -> title0.performAccessibilityAction(
        android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null), 150);
    return l;
  }

  private TextView heading(String text, int sp) {
    TextView t = new TextView(this);
    t.setText(text);
    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
    t.setTypeface(Typeface.DEFAULT_BOLD);
    t.setPadding(0, dp(12), 0, dp(6));
    if (Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
    return t;
  }

  // A label TalkBack reads with the control after it (a drop-down list or a text box).
  private void labelled(LinearLayout l, String text, View control) {
    TextView t = label(text);
    if (control.getId() == View.NO_ID) control.setId(View.generateViewId());
    t.setLabelFor(control.getId());
    l.addView(t);
    l.addView(control);
  }

  // A label shown for sighted people only: the slider after it already says the same name to TalkBack.
  private TextView silentLabel(String text) {
    TextView t = label(text);
    t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    return t;
  }

  private TextView label(String text) {
    TextView t = new TextView(this);
    t.setText(text);
    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
    t.setPadding(0, dp(4), 0, dp(4));
    return t;
  }

  private Button button(LinearLayout parent, String text, View.OnClickListener on) {
    Button b = new Button(this);
    b.setText(text);
    b.setAllCaps(false);
    b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
    b.setOnClickListener(on);
    parent.addView(b, new LinearLayout.LayoutParams(-1, -2));
    return b;
  }

  private void message(String title, String text) {
    new AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null).show();
  }

  // Runs blocking core work on the background thread, then done on the main thread if the screen is the same.
  private interface Work { String run(); }
  private interface Done { void done(String result); }

  private void background(Work w, Done d) {
    final int token = screenToken;
    worker.execute(() -> {
      String r;
      try {
        r = w.run();
      } catch (Throwable t) {
        r = "{\"error\":\"" + t.getClass().getSimpleName() + "\"}";
      }
      final String result = r;
      runOnUiThread(() -> {
        if (token == screenToken && !isFinishing()) d.done(result);
      });
    });
  }

  private static JSONObject obj(String s) {
    try {
      return new JSONObject(s);
    } catch (Exception e) {
      return new JSONObject();
    }
  }

  private static JSONArray arr(String s) {
    try {
      return new JSONArray(s);
    } catch (Exception e) {
      return new JSONArray();
    }
  }

  // ---- Home: Now Playing and every page ------------------------------------------------------------------
  private void showHome() {
    backStack.clear();
    LinearLayout l = page("Berry Burst Radio", true);
    l.addView(heading("Now Playing", 20));
    npStation = label("");
    npStation.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
    l.addView(npStation);
    npTitle = label("");
    l.addView(npTitle);
    npInfo = label("");
    l.addView(npInfo);
    npRecording = label("");
    l.addView(npRecording);
    btnPlay = button(l, "Play", v -> radio.command(() -> {
      if (!radio.last.optBoolean("active") && radio.last.optString("station").isEmpty()) Native.resumeLast();
      else Native.togglePlay();
    }));
    button(l, "Stop", v -> radio.command(Native::stop));
    button(l, "Previous Favorite", v -> radio.command(() -> Native.nextFavorite(-1)));
    button(l, "Next Favorite", v -> radio.command(() -> Native.nextFavorite(1)));
    btnFavorite = button(l, "Add to Favorites", v -> radio.command(Native::toggleFavoriteCurrent));
    btnRecord = button(l, "Record", v -> radio.command(Native::toggleRecording));
    button(l, "What's Playing", v -> message("What's playing", Native.describeNowPlaying()));
    l.addView(silentLabel("Volume"));
    volume = new SeekBar(this);
    volume.setMax(100);
    volume.setContentDescription("Volume");
    volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
        if (!settingVolume) Native.setVolume(p / 100f);
      }
      @Override public void onStartTrackingTouch(SeekBar s) {}
      @Override public void onStopTrackingTouch(SeekBar s) {}
    });
    l.addView(volume, new LinearLayout.LayoutParams(-1, dp(48)));
    btnMute = button(l, "Mute", v -> radio.command(Native::toggleMute));

    l.addView(heading("Listen", 20));
    button(l, "Favorites", v -> go(() -> showStations("Favorites", null, "favorites")));
    button(l, "Recently Played", v -> go(() -> showStations("Recently Played", null, "recents")));
    l.addView(heading("Discover", 20));
    button(l, "Search", v -> go(this::showSearch));
    button(l, "Popular Worldwide", v -> go(() -> showStations("Popular Worldwide", q("order", "popular"), null)));
    button(l, "Trending Now", v -> go(() -> showStations("Trending Now", q("order", "trending"), null)));
    button(l, "Near Me", v -> go(this::showNearMe));
    button(l, "HD Radio", v -> go(() -> showStations("HD Radio", q("hd", true), null)));
    button(l, "Internet Radio", v -> go(() -> showFacets("Internet Radio", "internet", "")));
    button(l, "Countries", v -> go(() -> showFacets("Countries", "countries", "")));
    button(l, "Genres", v -> go(() -> showFacets("Genres", "genres", "")));
    button(l, "Languages", v -> go(() -> showFacets("Languages", "languages", "")));
    l.addView(heading("Sound", 20));
    button(l, "Radio Sound", v -> go(this::showSound));
    l.addView(heading("App", 20));
    button(l, "Add a Station by Its Address", v -> addByAddress());
    button(l, "Settings", v -> go(this::showSettings));
    button(l, "Help", v -> go(this::showHelp));
    onStatus(radio.last);
  }

  private static JSONObject q(String k, Object v) {
    JSONObject o = new JSONObject();
    try {
      o.put(k, v);
    } catch (Exception ignored) {
    }
    return o;
  }

  private void showNearMe() {
    JSONObject s = obj(Native.settings());
    JSONObject query = q("countryCode", Native.homeCountry());
    try {
      query.put("state", s.optString("homeState"));
    } catch (Exception ignored) {
    }
    showStations("Near Me", query, null);
  }

  // ---- station lists ---------------------------------------------------------------------------------------
  private interface Options { void open(int pos); }
  private Options optionsFor;

  private final class StationAdapter extends ArrayAdapter<JSONObject> {
    StationAdapter(List<JSONObject> items) {
      super(MainActivity.this, android.R.layout.simple_list_item_1, items);
    }

    @Override public View getView(int pos, View v, ViewGroup parent) {
      TextView t = (TextView) super.getView(pos, v, parent);
      JSONObject s = getItem(pos);
      StringBuilder b = new StringBuilder(s.optString("display", s.optString("name")));
      if (s.optBoolean("favorite")) b.append(", a favorite");
      for (String k : new String[] {"location", "genre", "quality"}) {
        String x = s.optString(k);
        if (!x.isEmpty()) b.append("\n").append(x);
      }
      t.setText(b.toString());
      t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
      t.setPadding(dp(8), dp(10), dp(8), dp(10));
      t.setAccessibilityDelegate(new View.AccessibilityDelegate() {
        @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
          super.onInitializeAccessibilityNodeInfo(host, info);
          info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.action_station_options, "Station options"));
        }
        @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
          if (action == R.id.action_station_options && optionsFor != null) {
            optionsFor.open(pos);
            return true;
          }
          return super.performAccessibilityAction(host, action, args);
        }
      });
      return t;
    }
  }

  // source: "favorites", "recents", or null to search the directory with query.
  private void showStations(String title, JSONObject query, String source) {
    LinearLayout l = page(title, false);
    TextView status = label(source == null ? "Loading stations..." : "");
    if (Build.VERSION.SDK_INT >= 19) status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    l.addView(status);
    List<JSONObject> items = new ArrayList<>();
    StationAdapter adapter = new StationAdapter(items);
    ListView list = new ListView(this);
    Button more = new Button(this);
    more.setText("More Stations");
    more.setAllCaps(false);
    list.addFooterView(more);
    more.setVisibility(View.GONE);
    list.setAdapter(adapter);
    l.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
    final int[] offset = {0};
    Runnable[] load = new Runnable[1];
    load[0] = () -> {
      if (source != null) {
        JSONArray a = arr(source.equals("favorites") ? Native.favorites() : Native.recents());
        items.clear();
        for (int i = 0; i < a.length(); ++i) items.add(a.optJSONObject(i));
        adapter.notifyDataSetChanged();
        status.setText(items.isEmpty()
            ? (source.equals("favorites") ? "No favorites yet. Play a station, then choose Add to Favorites."
                                          : "Nothing played yet.")
            : items.size() + (items.size() == 1 ? " station." : " stations."));
        return;
      }
      JSONObject qq = obj(query.toString());
      try {
        qq.put("offset", offset[0]);
      } catch (Exception ignored) {
      }
      background(() -> Native.search(qq.toString()), r -> {
        JSONObject res = obj(r);
        JSONArray a = res.optJSONArray("stations");
        int before = items.size();
        if (a != null) for (int i = 0; i < a.length(); ++i) items.add(a.optJSONObject(i));
        adapter.notifyDataSetChanged();
        offset[0] += 200;
        more.setVisibility(res.optBoolean("more") ? View.VISIBLE : View.GONE);
        String err = res.optString("error");
        if (items.isEmpty()) status.setText(err.isEmpty() ? "No stations found." : err);
        else status.setText(items.size() + " stations" + (before > 0 ? ", " + (items.size() - before) + " more." : ".")
            + (err.isEmpty() ? "" : " " + err));
      });
    };
    more.setOnClickListener(v -> {
      status.setText("Loading more stations...");
      load[0].run();
    });
    list.setOnItemClickListener((p, v, pos, id) -> {
      if (pos >= items.size()) return;
      JSONObject s = items.get(pos);
      radio.command(() -> Native.play(s.toString()));
    });
    optionsFor = pos -> {
      if (pos < items.size()) stationMenu(items.get(pos), pos, source, load[0]);
    };
    list.setOnItemLongClickListener((p, v, pos, id) -> {
      if (pos >= items.size()) return false;
      optionsFor.open(pos);
      return true;
    });
    load[0].run();
  }

  private void stationMenu(JSONObject s, int pos, String source, Runnable reload) {
    boolean fav = s.optBoolean("favorite") || "favorites".equals(source);
    List<String> opts = new ArrayList<>();
    opts.add("Play");
    opts.add(fav ? "Remove from Favorites" : "Add to Favorites");
    if ("favorites".equals(source)) {
      opts.add("Move Up");
      opts.add("Move Down");
    }
    opts.add("Details");
    new AlertDialog.Builder(this).setTitle(s.optString("display", s.optString("name")))
        .setItems(opts.toArray(new String[0]), (d, which) -> {
          String o = opts.get(which);
          switch (o) {
            case "Play": radio.command(() -> Native.play(s.toString())); break;
            case "Add to Favorites": radio.command(() -> Native.addFavorite(s.toString())); reload.run(); break;
            case "Remove from Favorites": radio.command(() -> Native.removeFavorite(s.toString())); reload.run(); break;
            case "Move Up": Native.moveFavorite(pos, -1); reload.run(); break;
            case "Move Down": Native.moveFavorite(pos, 1); reload.run(); break;
            default: {
              StringBuilder b = new StringBuilder();
              for (String k : new String[] {"location", "genre", "quality", "language", "homepage", "url"}) {
                String x = s.optString(k);
                if (!x.isEmpty()) b.append(k.substring(0, 1).toUpperCase()).append(k.substring(1)).append(": ")
                    .append(x).append("\n");
              }
              message(s.optString("display", s.optString("name")), b.toString().trim());
            }
          }
        }).show();
  }

  // ---- Countries, Genres, Languages, Internet Radio ------------------------------------------------------
  private void showFacets(String title, String kind, String code) {
    LinearLayout l = page(title, false);
    TextView status = label("Loading...");
    l.addView(status);
    List<JSONObject> items = new ArrayList<>();
    ArrayAdapter<JSONObject> adapter = new ArrayAdapter<JSONObject>(this, android.R.layout.simple_list_item_1, items) {
      @Override public View getView(int pos, View v, ViewGroup parent) {
        TextView t = (TextView) super.getView(pos, v, parent);
        JSONObject f = getItem(pos);
        int n = f.optInt("count");
        t.setText(f.optString("display") + (n > 0 ? ", " + n + (n == 1 ? " station" : " stations") : ""));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        return t;
      }
    };
    ListView list = new ListView(this);
    list.setAdapter(adapter);
    l.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
    background(() -> Native.facets(kind, code), r -> {
      JSONObject res = obj(r);
      JSONArray a = res.optJSONArray("facets");
      if (a != null) for (int i = 0; i < a.length(); ++i) items.add(a.optJSONObject(i));
      adapter.notifyDataSetChanged();
      String err = res.optString("error");
      status.setText(items.isEmpty() ? (err.isEmpty() ? "Nothing found." : err) : items.size() + " to choose from.");
    });
    list.setOnItemClickListener((p, v, pos, id) -> {
      JSONObject f = items.get(pos);
      String name = f.optString("display");
      JSONObject query;
      switch (kind) {
        case "countries": query = q("countryCode", f.optString("code")); break;
        case "genres": query = q("tag", f.optString("name")); break;
        case "languages": query = q("language", f.optString("name")); break;
        default: {
          query = q("internet", true);
          if (!"*".equals(f.optString("name"))) {
            try {
              query.put("tag", f.optString("name"));
            } catch (Exception ignored) {
            }
          }
        }
      }
      final JSONObject qq = query;
      go(() -> showStations(name, qq, null));
    });
  }

  // ---- Search ------------------------------------------------------------------------------------------------
  private String lastSearch = "";
  private boolean lastHd;
  private int lastSort;

  private void showSearch() {
    LinearLayout l = page("Search", true);
    EditText name = new EditText(this);
    name.setHint("Station name");
    name.setSingleLine(true);
    name.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
    name.setText(lastSearch);
    l.addView(name);
    CheckBox hd = new CheckBox(this);
    hd.setText("HD Radio stations only");
    hd.setChecked(lastHd);
    l.addView(hd);
    String[] sortNames = {"Most popular", "Trending", "Most votes", "Name", "Recently changed", "Best sound quality"};
    String[] sortIds = {"popular", "trending", "votes", "name", "changed", "bitrate"};
    Spinner sort = spinner(sortNames, "Sort by");
    sort.setSelection(lastSort);
    labelled(l, "Sort by", sort);
    Runnable doSearch = () -> {
      lastSearch = name.getText().toString().trim();
      lastHd = hd.isChecked();
      lastSort = sort.getSelectedItemPosition();
      if (lastSearch.isEmpty() && !lastHd) {
        message("Search", "Type some words of the station's name first.");
        return;
      }
      JSONObject query = q("name", lastSearch);
      try {
        query.put("hd", lastHd);
        query.put("order", sortIds[lastSort]);
      } catch (Exception ignored) {
      }
      go(() -> showStations("Search results for " + (lastSearch.isEmpty() ? "HD Radio" : lastSearch), query, null));
    };
    name.setOnEditorActionListener((v, action, e) -> {
      if (action == EditorInfo.IME_ACTION_SEARCH) {
        doSearch.run();
        return true;
      }
      return false;
    });
    button(l, "Search", v -> doSearch.run());
  }

  private Spinner spinner(String[] items, String description) {
    Spinner s = new Spinner(this);
    ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
    a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    s.setAdapter(a);
    s.setId(View.generateViewId());
    s.setPrompt(description);
    return s;
  }

  // Calls on only when the person changes the choice, not when the screen sets it.
  private void onChoose(Spinner s, java.util.function.IntConsumer on) {
    final boolean[] ready = {false};
    s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
      @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
        if (ready[0]) on.accept(pos);
        ready[0] = true;
      }
      @Override public void onNothingSelected(AdapterView<?> p) {}
    });
  }

  // ---- Radio Sound ---------------------------------------------------------------------------------------------
  private void showSound() {
    LinearLayout l = page("Radio Sound", true);
    l.addView(label("Make any station sound like a real radio. Choose a type of radio, a brand and a model. "
        + "The station plays through that radio as soon as you choose."));
    JSONObject cur = obj(Native.currentRadio());
    JSONArray types = arr(Native.radioTypes());
    String cat = cur.optString("categoryId", "original");
    if (cur.optString("id").equals("original")) cat = "original";
    String[] typeNames = new String[types.length()];
    int typeSel = 0;
    for (int i = 0; i < types.length(); ++i) {
      typeNames[i] = types.optJSONObject(i).optString("name");
      if (types.optJSONObject(i).optString("id").equals(cat)) typeSel = i;
    }
    Spinner type = spinner(typeNames, "Type of radio");
    type.setSelection(typeSel);
    labelled(l, "Type of radio", type);
    final String category = cat;
    onChoose(type, pos -> {
      String id = types.optJSONObject(pos).optString("id");
      if (id.equals("original")) Native.selectProfile("original");
      else Native.selectCategory(id);
      radio.tickNow();
      showSound();
    });
    if (!category.equals("original")) {
      JSONArray brands = arr(Native.brands(category));
      String[] brandNames = new String[brands.length()];
      int brandSel = 0;
      for (int i = 0; i < brands.length(); ++i) {
        brandNames[i] = brands.optString(i);
        if (brandNames[i].equals(cur.optString("brand"))) brandSel = i;
      }
      Spinner brand = spinner(brandNames, "Brand");
      brand.setSelection(brandSel);
      labelled(l, "Brand", brand);
      onChoose(brand, pos -> {
        Native.selectBrand(category, brandNames[pos]);
        radio.tickNow();
        showSound();
      });
      if (brandNames.length > 0) {
        JSONArray models = arr(Native.models(category, brandNames[brandSel]));
        String[] modelNames = new String[models.length()];
        int modelSel = 0;
        for (int i = 0; i < models.length(); ++i) {
          modelNames[i] = models.optJSONObject(i).optString("label");
          if (models.optJSONObject(i).optString("id").equals(cur.optString("id"))) modelSel = i;
        }
        Spinner model = spinner(modelNames, "Model");
        model.setSelection(modelSel);
        labelled(l, "Model", model);
        onChoose(model, pos -> {
          Native.selectProfile(models.optJSONObject(pos).optString("id"));
          radio.tickNow();
          showSound();
        });
      }
    }
    l.addView(heading(cur.optString("title", "Original Sound"), 20));
    if (!cur.optString("description").isEmpty()) l.addView(label(cur.optString("description")));
    CheckBox orig = new CheckBox(this);
    orig.setText("Original Sound (no radio effects)");
    orig.setChecked(cur.optBoolean("bypass"));
    orig.setOnCheckedChangeListener((v, on) -> radio.command(Native::toggleOriginalSound));
    l.addView(orig);
    if (category.equals("original")) return;

    l.addView(heading("Adjust this radio", 20));
    JSONObject k = cur.optJSONObject("knobs");
    if (k == null) k = new JSONObject();
    final JSONObject knobs = k;
    knob(l, knobs, "reception", "Signal strength, weak to strong", 0, 1);
    knob(l, knobs, "tone", "Tone, dark to bright", -1, 1);
    knob(l, knobs, "bass", "Bass, less to more", -1, 1);
    knob(l, knobs, "noise", "Static, less to more", -1, 1);
    knob(l, knobs, "drive", "Drive, clean to overdriven", -1, 1);
    if (cur.optBoolean("battery")) {
      Spinner bat = spinner(new String[] {"Fresh", "Low", "Nearly dead"}, "Battery");
      bat.setSelection(knobs.optInt("battery"));
      labelled(l, "Battery", bat);
      onChoose(bat, pos -> {
        try {
          knobs.put("battery", pos);
        } catch (Exception ignored) {
        }
        Native.setKnobs(knobs.toString());
      });
    }
    button(l, "Reset This Radio's Knobs", v -> {
      Native.resetKnobs();
      showSound();
    });
  }

  private void knob(LinearLayout l, JSONObject knobs, String key, String name, double lo, double hi) {
    l.addView(silentLabel(name));
    SeekBar s = new SeekBar(this);
    s.setMax(100);
    s.setContentDescription(name);
    double v = knobs.optDouble(key, lo == 0 ? 0.85 : 0);
    s.setProgress((int) Math.round((v - lo) / (hi - lo) * 100));
    s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
        if (!user) return;
        try {
          knobs.put(key, lo + (hi - lo) * p / 100.0);
        } catch (Exception ignored) {
        }
        Native.setKnobs(knobs.toString());
      }
      @Override public void onStartTrackingTouch(SeekBar b) {}
      @Override public void onStopTrackingTouch(SeekBar b) {}
    });
    l.addView(s, new LinearLayout.LayoutParams(-1, dp(48)));
  }

  // ---- Settings ----------------------------------------------------------------------------------------------------
  private void showSettings() {
    LinearLayout l = page("Settings", true);
    JSONObject s = obj(Native.settings());
    Runnable save = () -> Native.setSettings(s.toString());

    l.addView(heading("When the app starts", 20));
    Spinner startup = spinner(new String[] {"Show a Resume button", "Play the last station"}, "When the app starts");
    startup.setSelection(s.optInt("startup"));
    TextView startupHeading = (TextView) l.getChildAt(l.getChildCount() - 1);
    startupHeading.setLabelFor(startup.getId());
    l.addView(startup);
    onChoose(startup, pos -> { put(s, "startup", pos); save.run(); });

    l.addView(heading("Announcements", 20));
    check(l, s, "announceTitles", "Announce song and show changes", save);
    check(l, s, "announceStatus", "Announce connecting and reconnecting", save);
    check(l, s, "speakAloud", "Also speak announcements with the phone's voice when TalkBack is off", save);

    l.addView(heading("Playing", 20));
    check(l, s, "tuningSounds", "Tuning sounds between stations", save);
    check(l, s, "autoReconnect", "Reconnect by itself, and follow stations that move", save);
    int[] bufs = {1000, 2000, 3000, 5000, 8000, 12000};
    Spinner buf = spinner(new String[] {"1 second", "2 seconds", "3 seconds", "5 seconds", "8 seconds", "12 seconds"},
        "Buffer");
    buf.setSelection(indexOf(bufs, s.optInt("bufferMs", 3000), 2));
    labelled(l, "Buffer (more is steadier, less starts sooner)", buf);
    onChoose(buf, pos -> { put(s, "bufferMs", bufs[pos]); save.run(); });

    l.addView(heading("Station lists", 20));
    check(l, s, "hideBroken", "Hide stations that fail the directory's checks", save);
    check(l, s, "playableOnly", "Hide stations this app can't play", save);
    check(l, s, "checkFavoritesAtStart", "Check favorites for moved stations at start", save);
    check(l, s, "scanInternetStreams", "Update the Internet Radio list once a day", save);
    EditText country = new EditText(this);
    country.setSingleLine(true);
    country.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
    country.setText(s.optString("homeCountry"));
    labelled(l, "Home country (two letters, like US; empty means this phone's region)", country);
    button(l, "Save Home Country", v -> {
      String c = country.getText().toString().trim().toUpperCase();
      if (!c.isEmpty() && c.length() != 2) {
        message("Home country", "Use two letters, like US, GB or CA.");
        return;
      }
      put(s, "homeCountry", c);
      put(s, "homeState", "");
      save.run();
      message("Home country", c.isEmpty() ? "Near Me now uses this phone's region." : "Near Me now uses " + c + ".");
    });
    TextView scan = label(s.optString("scanStatus"));
    l.addView(scan);
    button(l, "Update the Internet Radio List Now", v -> {
      radio.command(Native::scanInternetNow);
      scan.setText(obj(Native.settings()).optString("scanStatus"));
    });

    l.addView(heading("Recording", 20));
    Spinner what = spinner(new String[] {"What you hear", "The station without the radio sound",
        "The stream as the station sends it"}, "Record");
    what.setSelection(s.optInt("recordWhat"));
    labelled(l, "Record", what);
    onChoose(what, pos -> { put(s, "recordWhat", pos); save.run(); });
    Spinner fmt = spinner(new String[] {"AAC (m4a), small files", "FLAC, full quality", "WAV, full quality"},
        "File type");
    fmt.setSelection(s.optInt("recordFormat"));
    labelled(l, "File type", fmt);
    onChoose(fmt, pos -> { put(s, "recordFormat", pos); save.run(); });
    int[] kbps = {96, 128, 160, 192};
    Spinner q = spinner(new String[] {"96 kbps", "128 kbps", "160 kbps", "192 kbps"}, "AAC quality");
    q.setSelection(indexOf(kbps, s.optInt("recordKbps", 192), 3));
    labelled(l, "AAC quality", q);
    onChoose(q, pos -> { put(s, "recordKbps", kbps[pos]); save.run(); });
    check(l, s, "recordSplitBySong", "A file for each song", save);
    check(l, s, "recordKeepGoing", "Keep recording after changing stations", save);
    l.addView(label("Recordings are saved in: " + s.optString("recordingFolder")
        + ". On a computer connected by USB, this is in Android, data, " + getPackageName() + ", files, Music."));
  }

  private static int indexOf(int[] a, int v, int def) {
    for (int i = 0; i < a.length; ++i) if (a[i] == v) return i;
    return def;
  }

  private static void put(JSONObject o, String k, Object v) {
    try {
      o.put(k, v);
    } catch (Exception ignored) {
    }
  }

  private void check(LinearLayout l, JSONObject s, String key, String text, Runnable save) {
    CheckBox c = new CheckBox(this);
    c.setText(text);
    c.setChecked(s.optBoolean(key));
    c.setOnCheckedChangeListener((v, on) -> {
      put(s, key, on);
      save.run();
    });
    l.addView(c);
  }

  // ---- Add a station by its address ----------------------------------------------------------------------------
  private void addByAddress() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    l.setPadding(dp(16), dp(8), dp(16), 0);
    EditText url = new EditText(this);
    url.setHint("Stream address, like https://...");
    url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    l.addView(url);
    EditText name = new EditText(this);
    name.setHint("Name (optional)");
    l.addView(name);
    new AlertDialog.Builder(this).setTitle("Add a station by its address").setView(l)
        .setPositiveButton("Check", (d, w) -> {
          Native.addressListener = json -> {
            JSONObject r = obj(json);
            JSONObject st = r.optJSONObject("station");
            String s = st == null ? "{}" : st.toString();
            if (r.optBoolean("ok")) {
              new AlertDialog.Builder(this).setTitle("The station answered")
                  .setMessage("It plays. Add it to Favorites?")
                  .setPositiveButton("Add and Play", (d2, w2) -> radio.command(() -> Native.addStationByAddress(s, true)))
                  .setNeutralButton("Add", (d2, w2) -> radio.command(() -> Native.addStationByAddress(s, false)))
                  .setNegativeButton("Cancel", null).show();
            } else {
              new AlertDialog.Builder(this).setTitle("The station didn't play").setMessage(r.optString("error"))
                  .setPositiveButton("Add Anyway", (d2, w2) -> radio.command(() -> Native.addStationByAddress(s, false)))
                  .setNegativeButton("Cancel", null).show();
            }
          };
          if (radio.talkBackOn()) onAnnounce("Checking the address.");
          Native.checkAddress(url.getText().toString().trim(), name.getText().toString().trim());
        })
        .setNegativeButton("Cancel", null).show();
  }

  // ---- Help --------------------------------------------------------------------------------------------------------
  private void showHelp() {
    LinearLayout l = page("Help", true);
    String[][] parts = {
        {"Playing", "Choose a station from any list to play it. Double-tap and hold a station for more: add it to "
            + "Favorites, see its details, or move a favorite up or down. The line at the top of every screen tells "
            + "what's playing; double-tap it to go back to Now Playing."},
        {"With the screen off", "The station keeps playing. The notification and the lock screen have Play, Pause, "
            + "Stop and the next and previous favorite, and so do headset buttons. A phone call or another app's "
            + "sound pauses the station, and it plays again afterwards. Unplugging headphones pauses it."},
        {"Radio Sound", "Makes any station sound like one of 3,991 real radios: choose a type of radio, a brand and "
            + "a model. Original Sound turns the radio effects off."},
        {"Recording", "Record saves the station playing to a file: AAC, FLAC or WAV, chosen in Settings. "
            + "Settings also tells where the files are."},
        {"Adding your own station", "Add a Station by Its Address takes any stream address, such as your own "
            + "internet radio station."},
        {"About", "Berry Burst Radio " + Native.appVersion() + " for Android. Made by blindgamer "
            + "(github.com/blindgamer/berry-burst-radio). Android version in github.com/jhdrummer3/berry-burst-radio. "
            + "Free software under the GNU General Public License, version 3 or later. Stations come from the Radio "
            + "Browser directory (radio-browser.info) and the app's own list."},
    };
    for (String[] p : parts) {
      l.addView(heading(p[0], 20));
      l.addView(label(p[1]));
    }
  }

  @Override protected void onDestroy() {
    worker.shutdownNow();
    super.onDestroy();
  }
}
