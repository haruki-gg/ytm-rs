//! Anonymous song search on YouTube Music. A trimmed-down version of the desktop app's
//! `ytmapi` and `ytm`, which depend on much of the rest of the app.

use std::sync::Mutex;
use std::time::Duration;

use serde_json::{Value, json};

const ORIGIN: &str = "https://music.youtube.com";
pub const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";
const CONSENT: &str = "SOCS=CAISAiAD";
const FALLBACK_VERSION: &str = "1.20261006.10.00";
const ARTISTS: &str = "EgWKAQIgAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D";
const SONGS: &str = "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D";
// The desktop app's other search filters.
const ALBUMS: &str = "EgWKAQIYAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D";
const PLAYLISTS: &str = "EgeKAQQoADgBahIQAxAEEAkQDhAKEAUQERAQEBU%3D";
const COMMUNITY: &str = "EgeKAQQoAEABahIQAxAEEAkQDhAKEAUQERAQEBU%3D";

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

/// An anonymous request, so what is typed stays out of the account's search history.
async fn post(http: &reqwest::Client, endpoint: &str, mut body: Value) -> anyhow::Result<Value> {
    let web = web(http, false).await?;
    body["context"] = json!({"client": {"clientName": "WEB_REMIX", "clientVersion": web.version, "visitorData": web.visitor_data, "hl": "es-419", "gl": "MX"}});
    Ok(http
        .post(format!("{ORIGIN}/youtubei/v1/{endpoint}?prettyPrint=false"))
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
        .await?)
}

pub async fn songs(http: &reqwest::Client, query: &str) -> anyhow::Result<Value> {
    let resp = post(http, "search", json!({"query": query, "params": SONGS})).await?;
    Ok(Value::Array(rows(&resp).filter_map(song).collect()))
}

async fn artists(http: &reqwest::Client, query: &str) -> anyhow::Result<Vec<Value>> {
    let resp = post(http, "search", json!({"query": query, "params": ARTISTS})).await?;
    Ok(rows(&resp).filter_map(artist_row).collect())
}

async fn suggestions(http: &reqwest::Client, query: &str) -> anyhow::Result<Vec<String>> {
    let resp = post(http, "music/get_search_suggestions", json!({"input": query})).await?;
    let found = resp["contents"][0]["searchSuggestionsSectionRenderer"]["contents"].as_array();
    Ok(found
        .into_iter()
        .flatten()
        .filter_map(|s| s["searchSuggestionRenderer"]["suggestion"]["runs"].as_array())
        .map(|runs| runs.iter().filter_map(|x| x["text"].as_str()).collect())
        .collect())
}

/// What a search box shows while typing: all three at once. Songs are what matters:
/// the rest is left empty if it fails.
pub async fn live(http: &reqwest::Client, query: &str) -> anyhow::Result<Value> {
    // First, so the three don't each read music.youtube.com for a visitor ID.
    web(http, false).await?;
    let (songs, artists, suggestions) = tokio::join!(songs(http, query), artists(http, query), suggestions(http, query));
    Ok(json!({"songs": songs?, "artists": artists.unwrap_or_default(), "suggestions": suggestions.unwrap_or_default()}))
}

/// Albums or playlists for the words typed. Playlists are YouTube's own and then other
/// people's; one of the two failing leaves the other.
pub async fn lists(http: &reqwest::Client, query: &str, albums: bool) -> anyhow::Result<Value> {
    if albums {
        return Ok(Value::Array(lists_of(http, query, ALBUMS).await?));
    }
    web(http, false).await?;
    let (own, community) = tokio::join!(lists_of(http, query, PLAYLISTS), lists_of(http, query, COMMUNITY));
    let mut all = match (own, community) {
        (Err(e), Err(_)) => return Err(e),
        (own, community) => {
            let mut all = own.unwrap_or_default();
            all.extend(community.unwrap_or_default());
            all
        }
    };
    let mut seen = std::collections::HashSet::new();
    all.retain(|v| seen.insert(v["id"].as_str().unwrap_or_default().to_owned()));
    Ok(Value::Array(all))
}

async fn lists_of(http: &reqwest::Client, query: &str, params: &str) -> anyhow::Result<Vec<Value>> {
    let resp = post(http, "search", json!({"query": query, "params": params})).await?;
    Ok(rows(&resp).filter_map(list_row).collect())
}

/// An album's row (its page's id) or a playlist's (without the "VL" of its page's).
fn list_row(r: &Value) -> Option<Value> {
    let mut row = artist_row(r)?;
    let id = row["id"].as_str()?;
    let id = id.strip_prefix("VL").or_else(|| id.starts_with("MPRE").then_some(id))?.to_owned();
    row["id"] = id.into();
    Some(row)
}

/// A row that opens a page: an artist, album or playlist.
pub fn artist_row(r: &Value) -> Option<Value> {
    let id = r["navigationEndpoint"]["browseEndpoint"]["browseId"].as_str()?;
    let join = |i: usize| r["flexColumns"][i]["musicResponsiveListItemFlexColumnRenderer"]["text"]["runs"].as_array().map(|runs| runs.iter().filter_map(|x| x["text"].as_str()).collect::<String>()).unwrap_or_default();
    let thumb = r["thumbnail"]["musicThumbnailRenderer"]["thumbnail"]["thumbnails"].as_array().and_then(|t| t.last()).and_then(|t| t["url"].as_str()).unwrap_or_default();
    Some(json!({"id": id, "title": join(0), "subtitle": join(1), "thumbnail": thumb}))
}

/// A filtered search's rows.
fn rows(v: &Value) -> impl Iterator<Item = &Value> {
    let sections = v["contents"]["tabbedSearchResultsRenderer"]["tabs"][0]["tabRenderer"]["content"]["sectionListRenderer"]["contents"].as_array();
    sections.into_iter().flatten().filter_map(|s| s["musicShelfRenderer"]["contents"].as_array()).flatten().map(|item| &item["musicResponsiveListItemRenderer"])
}

pub fn song(r: &Value) -> Option<Value> {
    let column = |i: usize| r["flexColumns"][i]["musicResponsiveListItemFlexColumnRenderer"]["text"]["runs"].as_array();
    let join = |i: usize| column(i).map(|runs| runs.iter().filter_map(|x| x["text"].as_str()).collect::<String>()).unwrap_or_default();
    let id = r["playlistItemData"]["videoId"].as_str().or_else(|| column(0)?.iter().find_map(|x| x["navigationEndpoint"]["watchEndpoint"]["videoId"].as_str()))?;
    let title = join(0);
    let thumb = r["thumbnail"]["musicThumbnailRenderer"]["thumbnail"]["thumbnails"].as_array().and_then(|t| t.last()).and_then(|t| t["url"].as_str()).unwrap_or_default();
    // Present only on playlists the account can edit: needed to remove a song from one.
    let set_id = r["playlistItemData"]["playlistSetVideoId"].as_str().map(str::to_owned).or_else(|| {
        r["menu"]["menuRenderer"]["items"].as_array()?.iter().find_map(|i| i["menuServiceItemRenderer"]["serviceEndpoint"]["playlistEditEndpoint"]["actions"][0]["setVideoId"].as_str()).map(str::to_owned)
    });
    (!title.is_empty()).then(|| json!({ "id": id, "title": title, "subtitle": join(1), "thumbnail": thumb, "setId": set_id }))
}
