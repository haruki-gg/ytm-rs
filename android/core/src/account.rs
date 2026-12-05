//! The home page, and the signed-in library. Requests are signed as in the desktop app's `webmusic`
//! and the pages read as in its `ytm`. The app owns the cookies: each call takes
//! the current ones and returns those Google replaced.

use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use reqwest::header::HeaderMap;
use serde_json::{Value, json};
use sha1::{Digest, Sha1};

use crate::search::{self, UA};

const ORIGIN: &str = "https://music.youtube.com";
const ACCOUNTS: &str = "https://accounts.youtube.com";
const PLAYLISTS: &str = "4qmFsgIrEhdGRW11c2ljX2xpa2VkX3BsYXlsaXN0cxoQZ2dNR0tnUUlBQkFCb0FZQg%3D%3D";
const ALBUMS: &str = "4qmFsgIoEhRGRW11c2ljX2xpa2VkX2FsYnVtcxoQZ2dNR0tnUUlBQkFCb0FZQg%3D%3D";
const EXPIRED: &str = "Tu sesión venció: cierra sesión y vuelve a entrar";
/// How often fresh cookies are asked for, and the account's details read again.
const MAX_AGE: Duration = Duration::from_secs(10 * 60);
const MAX_PAGES: usize = 50;

#[derive(Clone)]
struct Info {
    sapisid: String,
    index: String,
    page_id: Option<String>,
    visitor_data: String,
    at: Instant,
}

struct Session {
    cookie: String,
    /// `Set-Cookie` lines to give back to the app.
    replaced: Vec<String>,
    info: Info,
}

fn get<'a>(cookie: &'a str, name: &str) -> Option<&'a str> {
    cookie.split(';').filter_map(|kv| kv.trim().split_once('=')).find(|(k, _)| *k == name).map(|(_, v)| v)
}

/// A youtube.com-wide cookie being set, not deleted.
fn replacement(line: &str) -> Option<(&str, &str)> {
    let mut parts = line.split(';');
    let (name, value) = parts.next()?.trim().split_once('=')?;
    let attributes: Vec<String> = parts.map(|a| a.trim().to_ascii_lowercase()).collect();
    let wide = attributes.iter().any(|a| a == "domain=.youtube.com" || a == "domain=youtube.com");
    let gone = value.is_empty() || attributes.iter().any(|a| a == "max-age=0");
    (wide && !gone).then_some((name, value))
}

impl Session {
    fn keep(&mut self, headers: &HeaderMap) {
        for line in headers.get_all("set-cookie").iter().filter_map(|c| c.to_str().ok()) {
            let Some((name, value)) = replacement(line) else { continue };
            let mut jar: Vec<String> = self.cookie.split(';').map(|kv| kv.trim().to_owned()).filter(|kv| kv.split_once('=').is_none_or(|(k, _)| k != name)).collect();
            jar.push(format!("{name}={value}"));
            self.cookie = jar.join("; ");
            self.replaced.push(line.to_owned());
        }
    }

    async fn open(http: &reqwest::Client, cookie: &str) -> anyhow::Result<Self> {
        static CACHE: Mutex<Option<Info>> = Mutex::new(None);
        let Some(sapisid) = get(cookie, "SAPISID").map(str::to_owned) else {
            // Signed out: browse as a visitor.
            let info = Info { sapisid: String::new(), index: "0".into(), page_id: None, visitor_data: String::new(), at: Instant::now() };
            return Ok(Session { cookie: "SOCS=CAISAiAD".into(), replaced: Vec::new(), info });
        };
        let cached = CACHE.lock().unwrap().clone().filter(|i| i.sapisid == sapisid && i.at.elapsed() < MAX_AGE);
        let empty = Info { sapisid, index: "0".into(), page_id: None, visitor_data: String::new(), at: Instant::now() };
        let mut session = Session { cookie: cookie.to_owned(), replaced: Vec::new(), info: cached.clone().unwrap_or(empty) };
        if cached.is_some() {
            return Ok(session);
        }
        // Google signs out a copy of a session that never takes new cookies.
        let rotated = http
            .post(format!("{ACCOUNTS}/RotateCookies"))
            .header("User-Agent", UA)
            .header("Origin", ACCOUNTS)
            .header("Content-Type", "application/json")
            .header("Cookie", &session.cookie)
            .body(r#"[000,"-0000000000000000000"]"#)
            .timeout(Duration::from_secs(15))
            .send()
            .await;
        match rotated {
            Ok(r) if r.status().is_success() => session.keep(r.headers()),
            Ok(r) => log::warn!("cookie rotation: HTTP {}", r.status()),
            Err(e) => log::warn!("cookie rotation: {e}"),
        }
        let resp = http.get("https://www.youtube.com/results?search_query=").header("User-Agent", UA).header("Cookie", &session.cookie).timeout(Duration::from_secs(20)).send().await?.error_for_status()?;
        session.keep(resp.headers());
        let html = resp.text().await?;
        anyhow::ensure!(html.contains("\"USER_SESSION_ID\":\""), EXPIRED);
        // "<page>||<user>" for a brand channel, "<user>||" for the account's own.
        session.info.page_id = search::between(&html, "\"datasyncId\":\"", "\"").and_then(|d| {
            let (page, user) = d.split_once("||")?;
            (!user.is_empty()).then(|| page.to_owned())
        });
        session.info.index = search::between(&html, "\"SESSION_INDEX\":\"", "\"").unwrap_or("0").to_owned();
        session.info.visitor_data = search::between(&html, "\"VISITOR_DATA\":\"", "\"").unwrap_or_default().to_owned();
        *CACHE.lock().unwrap() = Some(session.info.clone());
        Ok(session)
    }

    fn authorization(&self) -> anyhow::Result<String> {
        let ts = SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs();
        let parts: Vec<String> = [("SAPISIDHASH", "SAPISID"), ("SAPISID1PHASH", "__Secure-1PAPISID"), ("SAPISID3PHASH", "__Secure-3PAPISID")]
            .iter()
            .filter_map(|(scheme, name)| {
                let hash = Sha1::digest(format!("{ts} {} {ORIGIN}", get(&self.cookie, name)?));
                Some(format!("{scheme} {ts}_{hash:x}"))
            })
            .collect();
        anyhow::ensure!(!parts.is_empty(), EXPIRED);
        Ok(parts.join(" "))
    }

    async fn browse(&mut self, http: &reqwest::Client, body: Value) -> anyhow::Result<Value> {
        self.call(http, "browse", body).await
    }

    async fn call(&mut self, http: &reqwest::Client, endpoint: &str, mut body: Value) -> anyhow::Result<Value> {
        let web = search::web(http, false).await?;
        let visitor = if self.info.visitor_data.is_empty() { &web.visitor_data } else { &self.info.visitor_data };
        body["context"] = json!({"client": {"clientName": "WEB_REMIX", "clientVersion": web.version, "visitorData": visitor, "hl": "es-419", "gl": "MX"}});
        let mut req = http
            .post(format!("{ORIGIN}/youtubei/v1/{endpoint}?prettyPrint=false"))
            .header("User-Agent", UA)
            .header("Origin", ORIGIN)
            .header("X-Origin", ORIGIN)
            .header("Referer", ORIGIN)
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", &web.version)
            .header("X-Goog-Visitor-Id", visitor)
            .header("Cookie", &self.cookie)
            .timeout(Duration::from_secs(20));
        let signed_in = !self.info.sapisid.is_empty();
        if signed_in {
            req = req.header("X-Goog-AuthUser", &self.info.index).header("Authorization", self.authorization()?);
        }
        if let Some(page) = &self.info.page_id {
            req = req.header("X-Goog-PageId", page);
        }
        let resp = req.json(&body).send().await?.error_for_status()?;
        self.keep(resp.headers());
        let v: Value = resp.json().await?;
        let signed_out = v["responseContext"]["serviceTrackingParams"].as_array().into_iter().flatten().flat_map(|s| s["params"].as_array().into_iter().flatten()).any(|p| p["key"] == "logged_in" && p["value"] == "0");
        anyhow::ensure!(!(signed_in && signed_out), EXPIRED);
        Ok(v)
    }
}

fn list(v: &Value) -> &[Value] {
    v.as_array().map(Vec::as_slice).unwrap_or_default()
}

fn next_token(shelf: &Value, items: &Value) -> Option<String> {
    list(items)
        .iter()
        .find_map(|i| i["continuationItemRenderer"]["continuationEndpoint"]["continuationCommand"]["token"].as_str())
        .or_else(|| shelf["continuations"][0]["nextContinuationData"]["continuation"].as_str())
        .map(str::to_owned)
}

fn card(item: &Value) -> Option<Value> {
    let r = &item["musicTwoRowItemRenderer"];
    let id = r["navigationEndpoint"]["browseEndpoint"]["browseId"].as_str()?;
    // A playlist's page is "VL" and its id; an album's is named by its own.
    let id = id.strip_prefix("VL").or_else(|| id.starts_with("MPRE").then_some(id))?;
    let text = |v: &Value| list(&v["runs"]).iter().filter_map(|x| x["text"].as_str()).collect::<String>();
    let thumb = list(&r["thumbnailRenderer"]["musicThumbnailRenderer"]["thumbnail"]["thumbnails"]).last().and_then(|t| t["url"].as_str()).unwrap_or_default();
    // Only your own playlists offer to be edited or deleted.
    let editable = list(&r["menu"]["menuRenderer"]["items"]).iter().any(|i| {
        let n = &i["menuNavigationItemRenderer"];
        !n["navigationEndpoint"]["playlistEditorEndpoint"].is_null() || n["icon"]["iconType"] == "DELETE"
    });
    Some(json!({"id": id, "title": text(&r["title"]), "subtitle": text(&r["subtitle"]), "thumbnail": thumb, "editable": editable}))
}

/// The library's playlists, or with `albums` the albums saved to it.
pub async fn playlists(http: &reqwest::Client, cookie: &str, albums: bool) -> anyhow::Result<Value> {
    anyhow::ensure!(get(cookie, "SAPISID").is_some(), EXPIRED);
    let mut session = Session::open(http, cookie).await?;
    let v = session.browse(http, json!({"continuation": if albums { ALBUMS } else { PLAYLISTS }})).await?;
    let mut found = Vec::new();
    let mut token = None;
    for section in list(&v["continuationContents"]["sectionListContinuation"]["contents"]) {
        let grid = &section["gridRenderer"];
        found.extend(list(&grid["items"]).iter().filter_map(card));
        token = token.or_else(|| next_token(grid, &grid["items"]));
    }
    for _ in 0..MAX_PAGES {
        let Some(t) = token.take() else { break };
        let v = session.browse(http, json!({"continuation": t})).await?;
        let appended = &v["onResponseReceivedActions"][0]["appendContinuationItemsAction"]["continuationItems"];
        let grid = &v["continuationContents"]["gridContinuation"];
        let items = if appended.is_array() { appended } else { &grid["items"] };
        found.extend(list(items).iter().filter_map(card));
        token = next_token(grid, items);
    }
    Ok(json!({"items": found, "cookies": session.replaced}))
}

/// The artists the account follows, as Library > Artists lists them.
pub async fn artists(http: &reqwest::Client, cookie: &str) -> anyhow::Result<Value> {
    anyhow::ensure!(get(cookie, "SAPISID").is_some(), EXPIRED);
    let mut session = Session::open(http, cookie).await?;
    let v = session.browse(http, json!({"browseId": "FEmusic_library_corpus_artists"})).await?;
    let sections = &v["contents"]["singleColumnBrowseResultsRenderer"]["tabs"][0]["tabRenderer"]["content"]["sectionListRenderer"]["contents"];
    let row = |i: &Value| {
        let mut a = search::artist_row(&i["musicResponsiveListItemRenderer"])?;
        // "MPLA" and the channel's id is the artist inside the library: their own page opens.
        let id = a["id"].as_str()?;
        let id = id.strip_prefix("MPLA").unwrap_or(id).to_owned();
        a["id"] = id.into();
        Some(a)
    };
    let mut found = Vec::new();
    let mut token = None;
    // None followed: a message stands where the list would.
    if let Some(shelf) = list(sections).iter().map(|s| &s["musicShelfRenderer"]).find(|s| !s.is_null()) {
        found.extend(list(&shelf["contents"]).iter().filter_map(row));
        token = next_token(shelf, &shelf["contents"]);
    }
    for _ in 0..MAX_PAGES {
        let Some(t) = token.take() else { break };
        let v = session.browse(http, json!({"continuation": t})).await?;
        let appended = &v["onResponseReceivedActions"][0]["appendContinuationItemsAction"]["continuationItems"];
        let more = &v["continuationContents"]["musicShelfContinuation"];
        let items = if appended.is_array() { appended } else { &more["contents"] };
        let before = found.len();
        found.extend(list(items).iter().filter_map(row));
        if found.len() == before {
            break;
        }
        token = next_token(more, items);
    }
    Ok(json!({"items": found, "cookies": session.replaced}))
}

/// What the account played lately on YouTube Music, newest first, each song once.
pub async fn history(http: &reqwest::Client, cookie: &str) -> anyhow::Result<Value> {
    anyhow::ensure!(get(cookie, "SAPISID").is_some(), EXPIRED);
    let mut session = Session::open(http, cookie).await?;
    let v = session.browse(http, json!({"browseId": "FEmusic_history", "params": "oggECgIIAQ%3D%3D"})).await?;
    let sections = &v["contents"]["singleColumnBrowseResultsRenderer"]["tabs"][0]["tabRenderer"]["content"]["sectionListRenderer"]["contents"];
    let mut seen = std::collections::HashSet::new();
    let found: Vec<Value> = list(sections)
        .iter()
        .flat_map(|s| songs(&s["musicShelfRenderer"]["contents"]))
        .filter(|s| seen.insert(s["id"].as_str().unwrap_or_default().to_owned()))
        .collect();
    Ok(json!({"items": found, "cookies": session.replaced}))
}

fn songs(items: &Value) -> impl Iterator<Item = Value> {
    list(items).iter().filter_map(|i| search::song(&i["musicResponsiveListItemRenderer"]))
}

pub async fn playlist(http: &reqwest::Client, cookie: &str, id: &str) -> anyhow::Result<Value> {
    let mut session = Session::open(http, cookie).await?;
    // An album's page is named by its own id; a playlist's is "VL" and its id.
    let browse = if id.starts_with("MPRE") { id.to_owned() } else { format!("VL{id}") };
    let v = session.browse(http, json!({"browseId": browse})).await?;
    let two = &v["contents"]["twoColumnBrowseResultsRenderer"];
    // Your own playlists have the editable header.
    let head = &two["tabs"][0]["tabRenderer"]["content"]["sectionListRenderer"]["contents"][0];
    let owned = !head["musicEditablePlaylistDetailHeaderRenderer"].is_null();
    let head = if owned { &head["musicEditablePlaylistDetailHeaderRenderer"]["header"]["musicResponsiveHeaderRenderer"] } else { &head["musicResponsiveHeaderRenderer"] };
    // The id that saving it to the library needs: an album's is its playlist's, on the play button.
    let save_id = if id.starts_with("MPRE") {
        list(&head["buttons"]).iter().find_map(|b| {
            let play = &b["musicPlayButtonRenderer"]["playNavigationEndpoint"];
            [&play["watchPlaylistEndpoint"], &play["watchEndpoint"], &b["downloadButtonRenderer"]["command"]["offlinePlaylistEndpoint"]]
                .iter()
                .find_map(|e| e["playlistId"].as_str())
                .map(str::to_owned)
        })
    } else {
        Some(id.to_owned())
    };
    // An album's rows name no artist when it is the album's own.
    let by = if id.starts_with("MPRE") { runs_text(&head["straplineTextOne"]) } else { String::new() };
    let section = &v["contents"]["twoColumnBrowseResultsRenderer"]["secondaryContents"]["sectionListRenderer"]["contents"][0];
    let shelf = if section["musicPlaylistShelfRenderer"].is_null() { &section["musicShelfRenderer"] } else { &section["musicPlaylistShelfRenderer"] };
    let mut found: Vec<Value> = songs(&shelf["contents"]).collect();
    let mut token = next_token(shelf, &shelf["contents"]);
    for _ in 0..MAX_PAGES {
        let Some(t) = token.take() else { break };
        let v = session.browse(http, json!({"continuation": t})).await?;
        let appended = &v["onResponseReceivedActions"][0]["appendContinuationItemsAction"]["continuationItems"];
        let more = &v["continuationContents"]["musicPlaylistShelfContinuation"];
        let items = if appended.is_array() { appended } else { &more["contents"] };
        let before = found.len();
        found.extend(songs(items));
        // Mixes continue without end.
        if found.len() == before || (id.starts_with("RD") && found.len() >= 200) {
            break;
        }
        token = next_token(more, items);
    }
    if !by.is_empty() {
        for song in &mut found {
            if song["subtitle"].as_str().is_none_or(str::is_empty) {
                song["subtitle"] = by.clone().into();
            }
        }
    }
    // For a list opened from a link, which comes with no name.
    let title = runs_text(&head["title"]);
    let cover = list(&head["thumbnail"]["musicThumbnailRenderer"]["thumbnail"]["thumbnails"]).last().and_then(|t| t["url"].as_str()).unwrap_or_default();
    Ok(json!({"items": found, "owned": owned, "saveId": save_id, "title": title, "thumbnail": cover, "cookies": session.replaced}))
}

fn runs_text(v: &Value) -> String {
    list(&v["runs"]).iter().filter_map(|x| x["text"].as_str()).collect()
}

/// A song, playlist or album on the home page; other things (artists, channels) are left out.
fn home_item(item: &Value) -> Option<Value> {
    if let Some(mut song) = search::song(&item["musicResponsiveListItemRenderer"]) {
        song["kind"] = "song".into();
        return Some(song);
    }
    let r = &item["musicTwoRowItemRenderer"];
    let nav = &r["navigationEndpoint"];
    let (kind, id) = if let Some(video) = nav["watchEndpoint"]["videoId"].as_str() {
        ("song", video)
    } else {
        let browse = nav["browseEndpoint"]["browseId"].as_str()?;
        match browse.strip_prefix("VL") {
            Some(playlist) => ("list", playlist),
            None if browse.starts_with("MPRE") => ("list", browse),
            None => return None,
        }
    };
    let thumb = list(&r["thumbnailRenderer"]["musicThumbnailRenderer"]["thumbnail"]["thumbnails"]).last().and_then(|t| t["url"].as_str()).unwrap_or_default();
    Some(json!({"kind": kind, "id": id, "title": runs_text(&r["title"]), "subtitle": runs_text(&r["subtitle"]), "thumbnail": thumb}))
}

fn shelf(section: &Value) -> Option<Value> {
    let carousel = &section["musicCarouselShelfRenderer"];
    let items: Vec<Value> = list(&carousel["contents"]).iter().filter_map(home_item).collect();
    let title = runs_text(&carousel["header"]["musicCarouselShelfBasicHeaderRenderer"]["title"]);
    // Rows of songs are shown as a list; anything with covers as a carousel.
    let rows = list(&carousel["contents"]).iter().all(|i| i["musicTwoRowItemRenderer"].is_null());
    (!items.is_empty()).then(|| json!({"title": title, "rows": rows, "items": items}))
}

/// The home page's recommendations, filtered by a mood chip's `params` when given.
pub async fn home(http: &reqwest::Client, cookie: &str, params: Option<&str>) -> anyhow::Result<Value> {
    let mut session = Session::open(http, cookie).await?;
    let mut body = json!({"browseId": "FEmusic_home"});
    if let Some(p) = params {
        body["params"] = p.into();
    }
    let v = session.browse(http, body).await?;
    let page = &v["contents"]["singleColumnBrowseResultsRenderer"]["tabs"][0]["tabRenderer"]["content"]["sectionListRenderer"];
    let chips: Vec<Value> = list(&page["header"]["chipCloudRenderer"]["chips"])
        .iter()
        .filter_map(|c| {
            let chip = &c["chipCloudChipRenderer"];
            let params = chip["navigationEndpoint"]["browseEndpoint"]["params"].as_str()?;
            Some(json!({"title": runs_text(&chip["text"]), "params": params}))
        })
        .collect();
    let mut sections: Vec<Value> = list(&page["contents"]).iter().filter_map(shelf).collect();
    let mut token = page["continuations"][0]["nextContinuationData"]["continuation"].as_str().map(str::to_owned);
    for _ in 0..3 {
        let Some(t) = token.take() else { break };
        // A later page failing keeps what has loaded.
        let Ok(v) = session.browse(http, json!({"continuation": t})).await else { break };
        let more = &v["continuationContents"]["sectionListContinuation"];
        sections.extend(list(&more["contents"]).iter().filter_map(shelf));
        token = more["continuations"][0]["nextContinuationData"]["continuation"].as_str().map(str::to_owned);
    }
    Ok(json!({"chips": chips, "sections": sections, "cookies": session.replaced}))
}

/// What a song's "Related" tab shows: similar songs, playlists and more.
pub async fn related(http: &reqwest::Client, cookie: &str, id: &str) -> anyhow::Result<Value> {
    let mut session = Session::open(http, cookie).await?;
    let body = json!({"videoId": id, "playlistId": format!("RDAMVM{id}"), "enablePersistentPlaylistPanel": true, "isAudioOnly": true});
    let v = session.call(http, "next", body).await?;
    let tabs = &v["contents"]["singleColumnMusicWatchNextResultsRenderer"]["tabbedRenderer"]["watchNextTabbedResultsRenderer"]["tabs"];
    // The tab's page is named "MPTR…".
    let page = list(tabs).iter().filter_map(|t| t["tabRenderer"]["endpoint"]["browseEndpoint"]["browseId"].as_str()).find(|b| b.starts_with("MPTR"));
    let sections: Vec<Value> = match page {
        Some(page) => {
            let v = session.browse(http, json!({"browseId": page})).await?;
            list(&v["contents"]["sectionListRenderer"]["contents"]).iter().filter_map(shelf).collect()
        }
        None => Vec::new(),
    };
    Ok(json!({"sections": sections, "cookies": session.replaced}))
}

/// New releases (the Explore page) and the charts.
pub async fn explore(http: &reqwest::Client, cookie: &str) -> anyhow::Result<Value> {
    let mut session = Session::open(http, cookie).await?;
    let mut sections: Vec<Value> = Vec::new();
    let mut failed = None;
    for page in ["FEmusic_explore", "FEmusic_charts"] {
        // One page failing keeps the other.
        match session.browse(http, json!({"browseId": page})).await {
            Ok(v) => {
                let contents = &v["contents"]["singleColumnBrowseResultsRenderer"]["tabs"][0]["tabRenderer"]["content"]["sectionListRenderer"]["contents"];
                sections.extend(list(contents).iter().filter_map(shelf));
            }
            Err(e) => failed = Some(e),
        }
    }
    if sections.is_empty()
        && let Some(e) = failed
    {
        return Err(e);
    }
    Ok(json!({"sections": sections, "cookies": session.replaced}))
}

/// An artist's page: who they are, their top songs and their shelves of releases.
pub async fn artist(http: &reqwest::Client, cookie: &str, id: &str) -> anyhow::Result<Value> {
    let mut session = Session::open(http, cookie).await?;
    let v = session.browse(http, json!({"browseId": id})).await?;
    let immersive = &v["header"]["musicImmersiveHeaderRenderer"];
    let header = if immersive.is_null() { &v["header"]["musicVisualHeaderRenderer"] } else { immersive };
    let thumb = list(&header["thumbnail"]["musicThumbnailRenderer"]["thumbnail"]["thumbnails"]).last().and_then(|t| t["url"].as_str()).unwrap_or_default();
    let page = &v["contents"]["singleColumnBrowseResultsRenderer"]["tabs"][0]["tabRenderer"]["content"]["sectionListRenderer"]["contents"];
    let top = list(page).iter().map(|s| &s["musicShelfRenderer"]).find(|s| !s.is_null());
    let top_songs: Vec<Value> = top.map(|s| songs(&s["contents"]).collect()).unwrap_or_default();
    // The list of all their songs, which the top ones' title links to.
    let all = top.and_then(|s| s["title"]["runs"][0]["navigationEndpoint"]["browseEndpoint"]["browseId"].as_str()).and_then(|b| b.strip_prefix("VL"));
    let sections: Vec<Value> = list(page).iter().filter_map(shelf).collect();
    let button = &header["subscriptionButton"]["subscribeButtonRenderer"];
    Ok(json!({
        "channelId": button["channelId"].as_str(),
        "subscribed": button["subscribed"].as_bool() == Some(true),
        "name": runs_text(&header["title"]),
        "listeners": runs_text(&header["monthlyListenerCount"]),
        "thumbnail": thumb,
        "songs": top_songs,
        "allSongs": all,
        "sections": sections,
        "cookies": session.replaced,
    }))
}

fn panel_song(r: &Value) -> Option<Value> {
    let id = r["videoId"].as_str()?;
    let thumb = list(&r["thumbnail"]["thumbnails"]).last().and_then(|t| t["url"].as_str()).unwrap_or_default();
    Some(json!({"id": id, "title": runs_text(&r["title"]), "subtitle": runs_text(&r["longBylineText"]), "thumbnail": thumb}))
}

/// A song's mix, and from its own entry in it: its artist's and album's pages, and the
/// token that saves it to the library (signed in, and not saved yet).
pub async fn song_info(http: &reqwest::Client, cookie: &str, id: &str) -> anyhow::Result<Value> {
    let mut session = Session::open(http, cookie).await?;
    let body = json!({"videoId": id, "playlistId": format!("RDAMVM{id}"), "params": "wAEB8gECeAE%3D", "enablePersistentPlaylistPanel": true, "isAudioOnly": true, "tunerSettingValue": "AUTOMIX_SETTING_NORMAL"});
    let v = session.call(http, "next", body).await?;
    let panel = &v["contents"]["singleColumnMusicWatchNextResultsRenderer"]["tabbedRenderer"]["watchNextTabbedResultsRenderer"]["tabs"][0]["tabRenderer"]["content"]["musicQueueRenderer"]["content"]["playlistPanelRenderer"];
    let entries: Vec<&Value> = list(&panel["contents"])
        .iter()
        .map(|i| {
            let wrapped = &i["playlistPanelVideoWrapperRenderer"]["primaryRenderer"]["playlistPanelVideoRenderer"];
            if wrapped.is_null() { &i["playlistPanelVideoRenderer"] } else { wrapped }
        })
        .collect();
    let own = entries.iter().find(|e| e["videoId"] == id).copied().unwrap_or(&Value::Null);
    let link = |kind: &str| {
        list(&own["longBylineText"]["runs"]).iter().find_map(|run| {
            let browse = &run["navigationEndpoint"]["browseEndpoint"];
            let page = browse["browseEndpointContextSupportedConfigs"]["browseEndpointContextMusicConfig"]["pageType"].as_str()?;
            (page == kind).then(|| json!({"id": browse["browseId"], "name": run["text"]}))
        })
    };
    // The library toggle's token: adds the song when it is not saved, removes it when it is.
    let token = |wanted: &[&str]| {
        list(&own["menu"]["menuRenderer"]["items"]).iter().find_map(|i| {
            let toggle = &i["toggleMenuServiceItemRenderer"];
            let icon = toggle["defaultIcon"]["iconType"].as_str()?;
            wanted.contains(&icon).then(|| toggle["defaultServiceEndpoint"]["feedbackEndpoint"]["feedbackToken"].as_str()).flatten()
        })
    };
    let save = token(&["LIBRARY_ADD", "BOOKMARK_BORDER"]);
    let unsave = token(&["LIBRARY_SAVED", "BOOKMARK"]);
    let mix: Vec<Value> = entries.iter().filter_map(|e| panel_song(e)).filter(|s| s["id"] != id).collect();
    let this = panel_song(own);
    let (artist, album) = (link("MUSIC_PAGE_TYPE_ARTIST"), link("MUSIC_PAGE_TYPE_ALBUM"));
    Ok(json!({"own": this, "mix": mix, "artist": artist, "album": album, "save": save, "unsave": unsave, "cookies": session.replaced}))
}

/// A new private playlist holding `ids` (possibly none). The first hundred go in with it, the rest are added after.
pub async fn create_playlist(http: &reqwest::Client, cookie: &str, title: &str, ids: &[String]) -> anyhow::Result<Value> {
    anyhow::ensure!(get(cookie, "SAPISID").is_some(), "Inicia sesión en Biblioteca para usar esta opción");
    let mut session = Session::open(http, cookie).await?;
    let first = ids.len().min(100);
    let mut body = json!({"title": title, "description": "", "privacyStatus": "PRIVATE"});
    if first > 0 {
        body["videoIds"] = json!(&ids[..first]);
    }
    let made = session.call(http, "playlist/create", body).await?;
    let playlist = made["playlistId"].as_str().ok_or_else(|| anyhow::anyhow!("YouTube no creó la playlist"))?.to_owned();
    for chunk in ids[first..].chunks(100) {
        let actions: Vec<Value> = chunk.iter().map(|video| json!({"action": "ACTION_ADD_VIDEO", "addedVideoId": video})).collect();
        session.call(http, "browse/edit_playlist", json!({"playlistId": playlist, "actions": actions})).await?;
    }
    Ok(json!({"playlistId": playlist, "cookies": session.replaced}))
}

/// A change to the account: `like`, `unlike`, `save` or `unsave` (a library token), `add` (to a
/// playlist) or `remove` (from the playlist `target`, by the song's `set_id` in it).
/// Of whole lists, where `id` is the playlist's: `saveList`, `unsaveList`, `rename` (to `target`),
/// `privacy` (to `target`) and `delete`. `follow` and `unfollow` take an artist's channel id.
pub async fn change(http: &reqwest::Client, cookie: &str, kind: &str, id: &str, target: &str, set_id: &str) -> anyhow::Result<Value> {
    anyhow::ensure!(get(cookie, "SAPISID").is_some(), "Inicia sesión en Biblioteca para usar esta opción");
    let mut session = Session::open(http, cookie).await?;
    let (endpoint, body) = match kind {
        "like" => ("like/like", json!({"target": {"videoId": id}})),
        "unlike" => ("like/removelike", json!({"target": {"videoId": id}})),
        "save" | "unsave" => ("feedback", json!({"feedbackTokens": [target]})),
        "remove" => ("browse/edit_playlist", json!({"playlistId": target, "actions": [{"action": "ACTION_REMOVE_VIDEO", "removedVideoId": id, "setVideoId": set_id}]})),
        "add" => ("browse/edit_playlist", json!({"playlistId": target, "actions": [{"action": "ACTION_ADD_VIDEO", "addedVideoId": id}]})),
        "saveList" => ("like/like", json!({"target": {"playlistId": id}})),
        "unsaveList" => ("like/removelike", json!({"target": {"playlistId": id}})),
        // Only the name: the description stays as it is.
        "rename" => ("browse/edit_playlist", json!({"playlistId": id, "actions": [{"action": "ACTION_SET_PLAYLIST_NAME", "playlistName": target}]})),
        "privacy" => ("browse/edit_playlist", json!({"playlistId": id, "actions": [{"action": "ACTION_SET_PLAYLIST_PRIVACY", "playlistPrivacy": target}]})),
        "delete" => ("playlist/delete", json!({"playlistId": id})),
        // The entry `set_id` goes just before the entry `target`, or to the end without one.
        "move" => {
            let mut action = json!({"action": "ACTION_MOVE_VIDEO_BEFORE", "setVideoId": set_id});
            if !target.is_empty() {
                action["movedSetVideoIdSuccessor"] = target.into();
            }
            ("browse/edit_playlist", json!({"playlistId": id, "actions": [action]}))
        }
        "follow" => ("subscription/subscribe", json!({"channelIds": [id]})),
        "unfollow" => ("subscription/unsubscribe", json!({"channelIds": [id]})),
        _ => anyhow::bail!("unknown change"),
    };
    let v = session.call(http, endpoint, body).await?;
    let refused = v["status"].as_str().is_some_and(|s| !s.contains("SUCCEEDED")) || ((kind == "save" || kind == "unsave") && v["feedbackResponses"][0]["isProcessed"] != true);
    anyhow::ensure!(!refused, "YouTube no aceptó el cambio (¿la canción ya está o la lista no es tuya?)");
    Ok(json!({"cookies": session.replaced}))
}

/// The current player's signatureTimestamp: without it YouTube leaves the stats URL out.
async fn signature_timestamp(http: &reqwest::Client) -> anyhow::Result<u32> {
    static CACHE: Mutex<Option<(u32, Instant)>> = Mutex::new(None);
    let cached = *CACHE.lock().unwrap();
    if let Some((sts, at)) = cached
        && at.elapsed() < Duration::from_secs(6 * 60 * 60)
    {
        return Ok(sts);
    }
    let get = |url: String| http.get(url).header("User-Agent", UA).timeout(Duration::from_secs(30)).send();
    let iframe = get("https://www.youtube.com/iframe_api".to_owned()).await?.error_for_status()?.text().await?;
    // The address is escaped in the script: "...\/s\/player\/<id>\/...".
    let plain = iframe.replace('\\', "");
    let player = search::between(&plain, "/s/player/", "/").ok_or_else(|| anyhow::anyhow!("no player version"))?;
    let base = get(format!("https://www.youtube.com/s/player/{player}/player_ias.vflset/en_US/base.js")).await?.error_for_status()?.text().await?;
    let sts = ["signatureTimestamp:", "sts:"]
        .iter()
        .find_map(|key| {
            base.match_indices(key).find_map(|(i, _)| {
                let digits: String = base[i + key.len()..].chars().take_while(char::is_ascii_digit).collect();
                (digits.len() == 5).then(|| digits.parse::<u32>().ok()).flatten()
            })
        })
        .ok_or_else(|| anyhow::anyhow!("no signatureTimestamp"))?;
    *CACHE.lock().unwrap() = Some((sts, Instant::now()));
    Ok(sts)
}

/// Tells YouTube the account played a song, so it lands in its watch history, the way the
/// desktop app does: the player answer carries a stats address that is asked once.
pub async fn report_play(http: &reqwest::Client, cookie: &str, id: &str) -> anyhow::Result<Value> {
    anyhow::ensure!(get(cookie, "SAPISID").is_some(), EXPIRED);
    let mut session = Session::open(http, cookie).await?;
    let sts = signature_timestamp(http).await?;
    let body = json!({"videoId": id, "contentCheckOk": true, "racyCheckOk": true, "playbackContext": {"contentPlaybackContext": {"signatureTimestamp": sts}}});
    let v = session.call(http, "player", body).await?;
    let url = v["playbackTracking"]["videostatsPlaybackUrl"]["baseUrl"].as_str().ok_or_else(|| anyhow::anyhow!("no playback tracking address"))?;
    // A client playback nonce: 16 characters from the web player's alphabet.
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let mut x = SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos() as u64 | 1;
    let cpn: String = (0..16)
        .map(|_| {
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            ALPHABET[(x & 63) as usize] as char
        })
        .collect();
    let resp = http
        .get(url)
        .query(&[("ver", "2"), ("c", "WEB_REMIX"), ("cpn", cpn.as_str())])
        .header("User-Agent", UA)
        .header("Origin", ORIGIN)
        .header("X-Origin", ORIGIN)
        .header("Referer", ORIGIN)
        .header("X-Goog-AuthUser", &session.info.index)
        .header("Authorization", session.authorization()?)
        .header("Cookie", &session.cookie)
        .timeout(Duration::from_secs(15))
        .send()
        .await?;
    session.keep(resp.headers());
    resp.error_for_status()?;
    Ok(json!({"cookies": session.replaced}))
}
