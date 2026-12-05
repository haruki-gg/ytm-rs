//! JNI bridge between the Android app and the YouTube code shared with the desktop app.
//! Every call returns JSON: {"ok": ...} or {"error": "..."}.

// The desktop app's own file, so a fix there reaches Android too.
#[allow(dead_code)]
#[path = "../../../src/innertube.rs"]
mod innertube;

/// The part of the desktop app's `locale` that `innertube` uses.
mod locale {
    pub struct Locale {
        pub hl: &'static str,
        pub gl: &'static str,
    }
    pub const ENGLISH: Locale = Locale { hl: "en", gl: "US" };
}

mod account;
mod search;
mod spotify;

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::OnceLock;

use jni::JNIEnv;
use jni::objects::{JObject, JString};
use jni::sys::jstring;
use serde_json::{Value, json};

fn runtime() -> &'static tokio::runtime::Runtime {
    static RT: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
    RT.get_or_init(|| {
        android_logger::init_once(android_logger::Config::default().with_max_level(log::LevelFilter::Info).with_tag("ytmcore"));
        tokio::runtime::Builder::new_multi_thread().worker_threads(2).enable_all().build().expect("tokio runtime")
    })
}

fn http() -> &'static reqwest::Client {
    static HTTP: OnceLock<reqwest::Client> = OnceLock::new();
    HTTP.get_or_init(reqwest::Client::new)
}

/// `request` is a video id, or "low:" and one for the data saver.
async fn stream(request: &str) -> anyhow::Result<Value> {
    let (video_id, low) = match request.strip_prefix("low:") {
        Some(id) => (id, true),
        None => (request, false),
    };
    let web = search::web(http(), false).await?;
    if low {
        // Without a low quality stream, the usual one plays.
        match innertube::low_audio_stream(http(), video_id, &web.visitor_data).await {
            Ok(s) => return Ok(json!({ "url": s.url, "size": s.size, "userAgent": innertube::UA, "loudness": s.loudness_db })),
            Err(e) => log::warn!("low quality: {e:#}"),
        }
    }
    let found = match innertube::audio_stream(http(), video_id, &web.visitor_data, innertube::Want::Play).await {
        Ok(s) => Ok((s, innertube::UA)),
        Err(first) => {
            log::warn!("visionOS: {first:#}");
            // A fresh visitor ID, then the client that plays Made for Kids songs.
            let web = search::web(http(), true).await?;
            match innertube::audio_stream(http(), video_id, &web.visitor_data, innertube::Want::Play).await {
                Ok(s) => Ok((s, innertube::UA)),
                Err(_) => innertube::ios_producer_audio_stream(http(), video_id, &web.visitor_data).await.map(|s| (s, innertube::IOS_PRODUCER_UA)),
            }
        }
    };
    let (s, ua) = found?;
    Ok(json!({ "url": s.url, "size": s.size, "userAgent": ua, "loudness": s.loudness_db }))
}

fn reply<'l>(env: &mut JNIEnv<'l>, input: JString<'l>, run: impl FnOnce(String) -> anyhow::Result<Value>) -> jstring {
    let result = env.get_string(&input).map(String::from).map_err(anyhow::Error::from).and_then(|text| {
        catch_unwind(AssertUnwindSafe(|| run(text))).unwrap_or_else(|_| Err(anyhow::anyhow!("internal error")))
    });
    let out = match result {
        Ok(v) => json!({ "ok": v }),
        Err(e) => json!({ "error": format!("{e:#}") }),
    };
    env.new_string(out.to_string()).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_personal_ytmrs_Core_search<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, query: JString<'l>) -> jstring {
    reply(&mut env, query, |q| runtime().block_on(search::songs(http(), &q)))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_personal_ytmrs_Core_stream<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, video_id: JString<'l>) -> jstring {
    reply(&mut env, video_id, |id| runtime().block_on(stream(&id)))
}

/// Spotify, read as its web player does: {"op": "account" | "liked" | "playlist" | "link", "sp_dc": "...", "dir": "...", ...}.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_personal_ytmrs_Core_spotify<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, request: JString<'l>) -> jstring {
    reply(&mut env, request, |text| {
        let request: Value = serde_json::from_str(&text)?;
        runtime().block_on(spotify::handle(&request))
    })
}

/// `request`: {"cookie": "..."} for the library's playlists, plus "id" for one's songs.
/// "library": "albums" or "artists" reads those instead, "history": true what was played,
/// and "find": words (with "albums": true or false) searches albums or playlists.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_personal_ytmrs_Core_library<'l>(mut env: JNIEnv<'l>, _this: JObject<'l>, request: JString<'l>) -> jstring {
    reply(&mut env, request, |text| {
        let request: Value = serde_json::from_str(&text)?;
        let cookie = request["cookie"].as_str().unwrap_or_default();
        if let Some(query) = request["live"].as_str() {
            return runtime().block_on(search::live(http(), query));
        }
        if let Some(query) = request["find"].as_str() {
            return runtime().block_on(search::lists(http(), query, request["albums"].as_bool() == Some(true)));
        }
        if let Some(id) = request["report"].as_str() {
            return runtime().block_on(account::report_play(http(), cookie, id));
        }
        if let Some(id) = request["related"].as_str() {
            return runtime().block_on(account::related(http(), cookie, id));
        }
        if request["explore"].as_bool() == Some(true) {
            return runtime().block_on(account::explore(http(), cookie));
        }
        if request["history"].as_bool() == Some(true) {
            return runtime().block_on(account::history(http(), cookie));
        }
        if let Some(kind) = request["library"].as_str() {
            return runtime().block_on(async {
                match kind {
                    "artists" => account::artists(http(), cookie).await,
                    _ => account::playlists(http(), cookie, kind == "albums").await,
                }
            });
        }
        if let Some(id) = request["artist"].as_str() {
            return runtime().block_on(account::artist(http(), cookie, id));
        }
        if let Some(title) = request["create"].as_str() {
            let ids: Vec<String> = request["ids"].as_array().map(|a| a.iter().filter_map(|v| v.as_str().map(str::to_owned)).collect()).unwrap_or_default();
            return runtime().block_on(account::create_playlist(http(), cookie, title, &ids));
        }
        if let Some(id) = request["song"].as_str() {
            return runtime().block_on(async {
                match request["change"].as_str() {
                    Some(kind) => account::change(http(), cookie, kind, id, request["target"].as_str().unwrap_or_default(), request["setId"].as_str().unwrap_or_default()).await,
                    None => account::song_info(http(), cookie, id).await,
                }
            });
        }
        if request["home"].as_bool() == Some(true) {
            return runtime().block_on(account::home(http(), cookie, request["params"].as_str()));
        }
        match request["id"].as_str() {
            Some(id) => runtime().block_on(account::playlist(http(), cookie, id)),
            None => runtime().block_on(account::playlists(http(), cookie, false)),
        }
    })
}
