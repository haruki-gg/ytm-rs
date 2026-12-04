//! Anonymous song search on YouTube Music. A trimmed-down version of the desktop app's
//! `ytmapi` and `ytm`, which depend on much of the rest of the app.

use std::sync::Mutex;
use std::time::Duration;

use serde_json::{Value, json};

const ORIGIN: &str = "https://music.youtube.com";
pub const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";
const CONSENT: &str = "SOCS=CAISAiAD";
const FALLBACK_VERSION: &str = "1.20261006.10.00";
const SONGS: &str = "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D";

#[derive(Clone)]
pub struct Web {
    pub version: String,
    pub visitor_data: String,
}

pub fn between<'a>(s: &'a str, start: &str, end: &str) -> Option<&'a str> {
    let s = &s[s.find(start)? + start.len()..];
    Some(&s[..s.find(end)?])
}

/// The client version and visitor ID, read from music.youtube.com once per run.
pub async fn web(http: &reqwest::Client, fresh: bool) -> anyhow::Result<Web> {
    static CACHE: Mutex<Option<Web>> = Mutex::new(None);
    if !fresh && let Some(w) = CACHE.lock().unwrap().clone() {
        return Ok(w);
    }
    let html = http.get(ORIGIN).header("User-Agent", UA).header("Cookie", CONSENT).timeout(Duration::from_secs(20)).send().await?.error_for_status()?.text().await?;
    let visitor_data = between(&html, "\"VISITOR_DATA\":\"", "\"").ok_or_else(|| anyhow::anyhow!("no visitor data on the page"))?.to_owned();
    let version = between(&html, "\"INNERTUBE_CLIENT_VERSION\":\"", "\"").unwrap_or(FALLBACK_VERSION).to_owned();
    let w = Web { version, visitor_data };
    *CACHE.lock().unwrap() = Some(w.clone());
    Ok(w)
}

pub async fn songs(http: &reqwest::Client, query: &str) -> anyhow::Result<Value> {
    let web = web(http, false).await?;
    let body = json!({
        "context": {"client": {"clientName": "WEB_REMIX", "clientVersion": web.version, "visitorData": web.visitor_data, "hl": "es-419", "gl": "MX"}},
        "query": query,
        "params": SONGS,
    });
    let resp: Value = http
        .post(format!("{ORIGIN}/youtubei/v1/search?prettyPrint=false"))
        .header("User-Agent", UA)
        .header("Origin", ORIGIN)
        .header("Referer", ORIGIN)
        .header("Cookie", CONSENT)
        .header("X-YouTube-Client-Name", "67")
        .header("X-YouTube-Client-Version", &web.version)
        .header("X-Goog-Visitor-Id", &web.visitor_data)
        .timeout(Duration::from_secs(15))
        .json(&body)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    Ok(Value::Array(parse(&resp)))
}

fn parse(v: &Value) -> Vec<Value> {
    let sections = v["contents"]["tabbedSearchResultsRenderer"]["tabs"][0]["tabRenderer"]["content"]["sectionListRenderer"]["contents"].as_array();
    sections
        .into_iter()
        .flatten()
        .filter_map(|s| s["musicShelfRenderer"]["contents"].as_array())
        .flatten()
        .filter_map(|item| song(&item["musicResponsiveListItemRenderer"]))
        .collect()
}

pub fn song(r: &Value) -> Option<Value> {
    let column = |i: usize| r["flexColumns"][i]["musicResponsiveListItemFlexColumnRenderer"]["text"]["runs"].as_array();
    let join = |i: usize| column(i).map(|runs| runs.iter().filter_map(|x| x["text"].as_str()).collect::<String>()).unwrap_or_default();
    let id = r["playlistItemData"]["videoId"].as_str().or_else(|| column(0)?.iter().find_map(|x| x["navigationEndpoint"]["watchEndpoint"]["videoId"].as_str()))?;
    let title = join(0);
    let thumb = r["thumbnail"]["musicThumbnailRenderer"]["thumbnail"]["thumbnails"].as_array().and_then(|t| t.last()).and_then(|t| t["url"].as_str()).unwrap_or_default();
    (!title.is_empty()).then(|| json!({ "id": id, "title": title, "subtitle": join(1), "thumbnail": thumb }))
}
