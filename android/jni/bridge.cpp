// Berry Burst Radio for Android: the JNI bridge between the Java screens (Native.java) and the shared core.
// Commands run on Android's main thread, as the core asks of its front ends. Directory searches block, so
// Java runs them on a background thread (the directory is thread-safe). Everything goes back and forth as
// JSON text.
// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>

#include <deque>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

#include "android_glue.h"
#include "app_core.h"
#include "catalog.h"
#include "common.h"
#include "json.h"
#include "radio_dsp.h"

using namespace wd;

namespace {

AppCore* g_core = nullptr;
std::mutex g_postM;
std::deque<std::function<void()>> g_posted;  // run on the main thread by tick()
JavaVM* g_vm = nullptr;
jclass g_nativeClass = nullptr;
jmethodID g_onAddress = nullptr;

std::string js(JNIEnv* env, jstring s) {
  if (!s) return std::string();
  const char* c = env->GetStringUTFChars(s, nullptr);
  std::string out = c ? c : "";
  if (c) env->ReleaseStringUTFChars(s, c);
  return out;
}

// Java's modified UTF-8 can't take every 4-byte sequence through NewStringUTF; build the string from UTF-16.
jstring jout(JNIEnv* env, const std::string& s) {
  std::u16string u;
  u.reserve(s.size());
  for (size_t i = 0; i < s.size();) {
    unsigned char c = (unsigned char)s[i];
    uint32_t cp;
    int n;
    if (c < 0x80) { cp = c; n = 1; }
    else if ((c >> 5) == 6) { cp = c & 0x1f; n = 2; }
    else if ((c >> 4) == 14) { cp = c & 0x0f; n = 3; }
    else if ((c >> 3) == 30) { cp = c & 0x07; n = 4; }
    else { cp = 0xfffd; n = 1; }
    if (i + (size_t)n > s.size()) { cp = 0xfffd; n = 1; }
    for (int k = 1; k < n; ++k) cp = (cp << 6) | ((unsigned char)s[i + (size_t)k] & 0x3f);
    i += (size_t)n;
    if (cp >= 0x10000) {
      cp -= 0x10000;
      u.push_back((char16_t)(0xd800 + (cp >> 10)));
      u.push_back((char16_t)(0xdc00 + (cp & 0x3ff)));
    } else {
      u.push_back((char16_t)cp);
    }
  }
  return env->NewString((const jchar*)u.data(), (jsize)u.size());
}

Station stationFrom(const std::string& text) { return Station::fromJson(Json::parse(text)); }

Json stationJson(const Station& s) {
  Json j = s.toJson();
  j.set("location", s.location());
  j.set("quality", s.quality());
  j.set("genre", s.genre());
  j.set("favorite", g_core ? g_core->library().isFavorite(s) : false);
  if (g_core) j.set("display", g_core->library().displayName(s));
  return j;
}

Json stationList(const std::vector<Station>& v) {
  Json a = Json::array();
  for (auto& s : v) a.push(stationJson(s));
  return a;
}

Json facetList(const std::vector<Facet>& v) {
  Json a = Json::array();
  for (auto& f : v) {
    Json j = Json::object();
    j.set("name", f.name);
    j.set("code", f.code);
    j.set("display", f.display);
    j.set("count", f.stationCount);
    a.push(j);
  }
  return a;
}

Json settingsJson(const Settings& s) {
  Json j = Json::object();
  j.set("startup", s.startup);
  j.set("announceTitles", s.announceTitles);
  j.set("announceStatus", s.announceStatus);
  j.set("tuningSounds", s.tuningSounds);
  j.set("bufferMs", s.bufferMs);
  j.set("autoReconnect", s.autoReconnect);
  j.set("checkFavoritesAtStart", s.checkFavoritesAtStart);
  j.set("scanInternetStreams", s.scanInternetStreams);
  j.set("homeCountry", s.homeCountry);
  j.set("homeState", s.homeState);
  j.set("mainsHz", s.mainsHz);
  j.set("hideBroken", s.hideBroken);
  j.set("playableOnly", s.playableOnly);
  j.set("recordWhat", s.recordWhat);
  j.set("recordFormat", s.recordFormat);
  j.set("recordKbps", s.recordKbps);
  j.set("recordKeepGoing", s.recordKeepGoing);
  j.set("recordSplitBySong", s.recordSplitBySong);
  j.set("speakAloud", s.speakAloud);
  return j;
}

void settingsFrom(const Json& j, Settings& s) {
  s.startup = j["startup"].integer(s.startup) == Settings::AutoResume ? Settings::AutoResume : Settings::ShowResume;
  s.announceTitles = j["announceTitles"].boolean(s.announceTitles);
  s.announceStatus = j["announceStatus"].boolean(s.announceStatus);
  s.tuningSounds = j["tuningSounds"].boolean(s.tuningSounds);
  s.bufferMs = std::max(1000, std::min(15000, j["bufferMs"].integer(s.bufferMs)));
  s.autoReconnect = j["autoReconnect"].boolean(s.autoReconnect);
  s.checkFavoritesAtStart = j["checkFavoritesAtStart"].boolean(s.checkFavoritesAtStart);
  s.scanInternetStreams = j["scanInternetStreams"].boolean(s.scanInternetStreams);
  s.homeCountry = j["homeCountry"].str(s.homeCountry);
  s.homeState = j["homeState"].str(s.homeState);
  int hz = j["mainsHz"].integer(s.mainsHz);
  s.mainsHz = (hz == 50 || hz == 60) ? hz : 0;
  s.hideBroken = j["hideBroken"].boolean(s.hideBroken);
  s.playableOnly = j["playableOnly"].boolean(s.playableOnly);
  s.recordWhat = std::max(0, std::min(2, j["recordWhat"].integer(s.recordWhat)));
  s.recordFormat = std::max(0, std::min(2, j["recordFormat"].integer(s.recordFormat)));
  int k = j["recordKbps"].integer(s.recordKbps);
  s.recordKbps = (k == 96 || k == 128 || k == 160 || k == 192) ? k : 192;
  s.recordKeepGoing = j["recordKeepGoing"].boolean(s.recordKeepGoing);
  s.recordSplitBySong = j["recordSplitBySong"].boolean(s.recordSplitBySong);
  s.speakAloud = j["speakAloud"].boolean(s.speakAloud);
}

Json adjJson(const Adjustments& a) {
  Json j = Json::object();
  j.set("reception", a.reception);
  j.set("tone", a.tone);
  j.set("bass", a.bass);
  j.set("noise", a.noise);
  j.set("drive", a.drive);
  j.set("battery", a.battery);
  return j;
}

std::string categoryName(const std::string& id) {
  for (auto& c : profileCategories())
    if (c.id == id) return c.name;
  return id;
}

}  // namespace

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_io_github_jhdrummer3_berryburstradio_Native_##name
#define CORE_OR(v) \
  if (!g_core) return v

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
  g_vm = vm;
  JNIEnv* env = nullptr;
  if (vm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass net = env->FindClass("io/github/jhdrummer3/berryburstradio/Net");
  jclass nat = env->FindClass("io/github/jhdrummer3/berryburstradio/Native");
  if (!net || !nat) return JNI_ERR;
  androidInitJava(vm, env, net);
  g_nativeClass = (jclass)env->NewGlobalRef(nat);
  g_onAddress = env->GetStaticMethodID(g_nativeClass, "onAddressChecked", "(Ljava/lang/String;)V");
  return JNI_VERSION_1_6;
}

// "" when started, else why not.
FN(jstring, start)(JNIEnv* env, jclass, jstring dataDir, jstring musicDir, jstring country) {
  if (g_core) return jout(env, "");
  androidSetPaths(js(env, dataDir), js(env, musicDir), js(env, country));
  g_core = new AppCore();
  std::string err;
  bool ok = g_core->start(
      [](std::function<void()> f) {
        std::lock_guard<std::mutex> lk(g_postM);
        g_posted.push_back(std::move(f));
      },
      err);
  if (!ok) {
    delete g_core;
    g_core = nullptr;
    return jout(env, err.empty() ? "Berry Burst Radio couldn't start" : err);
  }
  return jout(env, "");
}

FN(void, shutdown)(JNIEnv*, jclass) {
  if (!g_core) return;
  g_core->shutdown();
  delete g_core;
  g_core = nullptr;
}

// About 4 times a second on the main thread: finished background work, then the sentences to announce.
FN(jobjectArray, tick)(JNIEnv* env, jclass) {
  std::vector<std::string> say;
  if (g_core) {
    std::deque<std::function<void()>> run;
    {
      std::lock_guard<std::mutex> lk(g_postM);
      run.swap(g_posted);
    }
    for (auto& f : run) f();
    say = g_core->tick();
  }
  jclass sc = env->FindClass("java/lang/String");
  jobjectArray a = env->NewObjectArray((jsize)say.size(), sc, nullptr);
  for (size_t i = 0; i < say.size(); ++i) {
    jstring s = jout(env, say[i]);
    env->SetObjectArrayElement(a, (jsize)i, s);
    env->DeleteLocalRef(s);
  }
  return a;
}

FN(jstring, status)(JNIEnv* env, jclass) {
  CORE_OR(jout(env, "{}"));
  PlayerStatus st = g_core->player().status();
  Station cur = g_core->currentStation();
  const Settings& set = g_core->library().settings;
  Json j = Json::object();
  j.set("state", playStateName(st.state));
  j.set("active", g_core->player().active());
  j.set("station", cur.empty() ? std::string() : g_core->library().displayName(cur));
  j.set("title", st.title);
  j.set("info", st.streamInfo);
  j.set("message", st.message);
  j.set("favorite", g_core->currentIsFavorite());
  j.set("canResume", g_core->canResume());
  j.set("volume", set.volume);
  j.set("muted", set.muted);
  j.set("recording", g_core->isRecording());
  j.set("recordingText", g_core->recordingStatusText());
  j.set("profile", g_core->profileSummary());
  j.set("bypass", set.bypass);
  j.set("signal", st.signal);
  return jout(env, j.dump());
}

FN(jstring, describeNowPlaying)(JNIEnv* env, jclass) {
  CORE_OR(jout(env, ""));
  return jout(env, g_core->describeNowPlaying());
}

FN(jstring, helpText)(JNIEnv* env, jclass) { return jout(env, helpTextLinux()); }
FN(jstring, appVersion)(JNIEnv* env, jclass) { return jout(env, kAppVersion); }

// ---- playing --------------------------------------------------------------------------------------
FN(void, play)(JNIEnv* env, jclass, jstring station) {
  CORE_OR();
  Station s = stationFrom(js(env, station));
  if (!s.empty()) g_core->play(s);
}
FN(void, togglePlay)(JNIEnv*, jclass) { CORE_OR(); g_core->togglePlay(); }
FN(void, stop)(JNIEnv*, jclass) { CORE_OR(); g_core->stop(); }
FN(void, resumeLast)(JNIEnv*, jclass) { CORE_OR(); g_core->resumeLast(); }
FN(void, nextFavorite)(JNIEnv*, jclass, jint dir) { CORE_OR(); g_core->nextFavorite(dir); }
FN(void, toggleFavoriteCurrent)(JNIEnv*, jclass) { CORE_OR(); g_core->toggleFavoriteCurrent(); }
FN(void, addFavorite)(JNIEnv* env, jclass, jstring station) {
  CORE_OR();
  g_core->addFavorite(stationFrom(js(env, station)));
}
FN(void, removeFavorite)(JNIEnv* env, jclass, jstring station) {
  CORE_OR();
  g_core->removeFavorite(stationFrom(js(env, station)));
}
FN(void, moveFavorite)(JNIEnv*, jclass, jint index, jint delta) {
  CORE_OR();
  g_core->library().moveFavorite(index, delta);
}
FN(void, setVolume)(JNIEnv*, jclass, jfloat v) { CORE_OR(); g_core->setVolume(v); }
FN(void, nudgeVolume)(JNIEnv*, jclass, jfloat d) { CORE_OR(); g_core->nudgeVolume(d); }
FN(void, toggleMute)(JNIEnv*, jclass) { CORE_OR(); g_core->toggleMute(); }
FN(void, toggleRecording)(JNIEnv*, jclass) { CORE_OR(); g_core->toggleRecording(); }
FN(jstring, recordingFolder)(JNIEnv* env, jclass) {
  CORE_OR(jout(env, ""));
  return jout(env, g_core->recordingFolder());
}

FN(jstring, favorites)(JNIEnv* env, jclass) {
  CORE_OR(jout(env, "[]"));
  std::vector<Station> v;
  for (auto& f : g_core->library().favorites) v.push_back(f.station);
  return jout(env, stationList(v).dump());
}
FN(jstring, recents)(JNIEnv* env, jclass) {
  CORE_OR(jout(env, "[]"));
  return jout(env, stationList(g_core->library().recents).dump());
}

// ---- the directory (blocking: call from a background thread) ---------------------------------------
FN(jstring, search)(JNIEnv* env, jclass, jstring queryJson) {
  CORE_OR(jout(env, "{\"error\":\"not started\"}"));
  Json q = Json::parse(js(env, queryJson));
  SearchQuery sq;
  sq.name = q["name"].str();
  sq.countryCode = q["countryCode"].str();
  sq.state = q["state"].str();
  sq.language = q["language"].str();
  sq.tag = q["tag"].str();
  sq.hdRadioOnly = q["hd"].boolean(false);
  sq.internetOnly = q["internet"].boolean(false);
  sq.hideBroken = g_core->library().settings.hideBroken;
  sq.playableOnly = g_core->library().settings.playableOnly;
  std::string order = q["order"].str("popular");
  if (order == "trending") sq.order = SearchQuery::Order::Trending;
  else if (order == "votes") sq.order = SearchQuery::Order::Votes;
  else if (order == "name") sq.order = SearchQuery::Order::Name;
  else if (order == "changed") sq.order = SearchQuery::Order::RecentlyChanged;
  else if (order == "bitrate") sq.order = SearchQuery::Order::Bitrate;
  sq.limit = 200;
  sq.offset = q["offset"].integer(0);
  std::vector<Station> out;
  std::string err;
  bool more = false;
  bool ok = g_core->directory().search(sq, out, err, &more);
  Json r = Json::object();
  r.set("stations", stationList(out));
  r.set("more", more);
  if (!ok) r.set("error", err.empty() ? std::string("The station directory didn't answer") : err);
  return jout(env, r.dump());
}

// kind: countries, states (code = country), languages, genres, internet
FN(jstring, facets)(JNIEnv* env, jclass, jstring kindJ, jstring codeJ) {
  CORE_OR(jout(env, "{\"error\":\"not started\"}"));
  std::string kind = js(env, kindJ), code = js(env, codeJ);
  std::vector<Facet> v;
  std::string err;
  bool ok = true;
  if (kind == "countries") ok = g_core->directory().countries(v, err);
  else if (kind == "states") ok = g_core->directory().states(code, v, err);
  else if (kind == "languages") ok = g_core->directory().languages(v, err);
  else if (kind == "genres") ok = g_core->directory().tags(v, err);
  else if (kind == "internet") {
    Facet all;
    all.name = "*";
    all.display = "All Internet Radio";
    all.stationCount = (int)catalogInternetCount();
    v.push_back(all);
    for (auto& f : catalogInternetGenres()) v.push_back(f);
  }
  Json r = Json::object();
  r.set("facets", facetList(v));
  if (!ok) r.set("error", err.empty() ? std::string("The station directory didn't answer") : err);
  return jout(env, r.dump());
}

FN(jstring, homeCountry)(JNIEnv* env, jclass) {
  CORE_OR(jout(env, "US"));
  return jout(env, g_core->homeCountry());
}

// ---- a station by its stream address -------------------------------------------------------------
FN(void, checkAddress)(JNIEnv* env, jclass, jstring address, jstring name) {
  CORE_OR();
  g_core->checkStreamAddress(js(env, address), js(env, name), [](const AppCore::AddressCheck& c) {
    JNIEnv* e = nullptr;
    if (g_vm->GetEnv((void**)&e, JNI_VERSION_1_6) != JNI_OK) return;  // always the main thread here
    Json j = Json::object();
    j.set("ok", c.ok);
    j.set("station", c.station.toJson());
    j.set("error", c.error);
    jstring s = jout(e, j.dump());
    e->CallStaticVoidMethod(g_nativeClass, g_onAddress, s);
    if (e->ExceptionCheck()) e->ExceptionClear();
    e->DeleteLocalRef(s);
  });
}
FN(void, addStationByAddress)(JNIEnv* env, jclass, jstring station, jboolean andPlay) {
  CORE_OR();
  g_core->addStationByAddress(stationFrom(js(env, station)), andPlay);
}

// ---- Radio Sound ------------------------------------------------------------------------------------
FN(jstring, radioTypes)(JNIEnv* env, jclass) {
  Json a = Json::array();
  Json orig = Json::object();
  orig.set("id", kOriginalProfileId);
  orig.set("name", "Original Sound");
  a.push(orig);
  for (auto& id : radioTypes()) {
    if (id == kOriginalProfileId) continue;
    Json j = Json::object();
    j.set("id", id);
    j.set("name", categoryName(id));
    a.push(j);
  }
  return jout(env, a.dump());
}
FN(jstring, brands)(JNIEnv* env, jclass, jstring cat) {
  Json a = Json::array();
  for (auto& b : brandsOfType(js(env, cat))) a.push(b);
  return jout(env, a.dump());
}
FN(jstring, models)(JNIEnv* env, jclass, jstring cat, jstring brand) {
  Json a = Json::array();
  const auto& all = radioProfiles();
  for (size_t i : modelsOf(js(env, cat), js(env, brand))) {
    const RadioProfileInfo& p = all[i];
    Json j = Json::object();
    j.set("id", p.id);
    j.set("label", modelLabel(p));
    j.set("title", radioTitle(p));
    j.set("description", p.description);
    a.push(j);
  }
  return jout(env, a.dump());
}
// The radio in use: its type, brand, model and description, and its knobs.
FN(jstring, currentRadio)(JNIEnv* env, jclass) {
  CORE_OR(jout(env, "{}"));
  const Settings& s = g_core->library().settings;
  Json j = Json::object();
  const RadioProfileInfo* p = findProfile(s.profileId);
  j.set("id", s.profileId);
  j.set("bypass", s.bypass);
  if (p) {
    j.set("categoryId", p->categoryId);
    j.set("brand", brandLabel(*p));
    j.set("title", radioTitle(*p));
    j.set("description", p->description);
    j.set("battery", p->batteryPowered);
  }
  j.set("knobs", adjJson(g_core->adjustments()));
  j.set("summary", g_core->profileSummary());
  return jout(env, j.dump());
}
FN(jstring, selectCategory)(JNIEnv* env, jclass, jstring cat) {
  CORE_OR(jout(env, ""));
  return jout(env, g_core->selectCategory(js(env, cat)));
}
FN(jstring, selectBrand)(JNIEnv* env, jclass, jstring cat, jstring brand) {
  CORE_OR(jout(env, ""));
  return jout(env, g_core->selectBrand(js(env, cat), js(env, brand)));
}
FN(void, selectProfile)(JNIEnv* env, jclass, jstring id) {
  CORE_OR();
  g_core->selectProfile(js(env, id));
}
FN(void, toggleOriginalSound)(JNIEnv*, jclass) { CORE_OR(); g_core->toggleOriginalSound(); }
FN(void, setKnobs)(JNIEnv* env, jclass, jstring knobs) {
  CORE_OR();
  Json j = Json::parse(js(env, knobs));
  Adjustments a = g_core->adjustments();
  auto c = [](double v, double lo, double hi) { return (float)std::max(lo, std::min(hi, v)); };
  a.reception = c(j["reception"].num(a.reception), 0, 1);
  a.tone = c(j["tone"].num(a.tone), -1, 1);
  a.bass = c(j["bass"].num(a.bass), -1, 1);
  a.noise = c(j["noise"].num(a.noise), -1, 1);
  a.drive = c(j["drive"].num(a.drive), -1, 1);
  a.battery = std::max(0, std::min(2, j["battery"].integer(a.battery)));
  g_core->setAdjustments(a);
}
FN(void, resetKnobs)(JNIEnv*, jclass) { CORE_OR(); g_core->resetAdjustments(); }

// ---- Settings -----------------------------------------------------------------------------------------
FN(jstring, settings)(JNIEnv* env, jclass) {
  CORE_OR(jout(env, "{}"));
  Json j = settingsJson(g_core->library().settings);
  j.set("scanStatus", g_core->internetScanStatus());
  j.set("recordingFolder", g_core->recordingFolder());
  return jout(env, j.dump());
}
FN(void, setSettings)(JNIEnv* env, jclass, jstring json) {
  CORE_OR();
  settingsFrom(Json::parse(js(env, json)), g_core->library().settings);
  g_core->applySettings();
}
FN(void, scanInternetNow)(JNIEnv*, jclass) { CORE_OR(); g_core->startInternetScan(true); }
