//! Spotify the way open.spotify.com's web player reads it: a TOTP-gated access token, a client
//! token and persisted GraphQL queries. A trimmed port of the desktop app's `transfer/spotify.rs`.
//!
//! Anonymously it reads public playlists, whole. With the `sp_dc` cookie that Spotify's own
//! sign-in page sets, it reads as that user: Liked Songs, library and private playlists.
//! No developer app, no Client ID, no Premium.

use std::collections::BTreeMap;
use std::path::Path;
use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use anyhow::{Context, Result, anyhow, bail, ensure};
use base64::Engine;
use hmac::{Hmac, Mac};
use serde_json::{Value, json};
use sha1::Sha1;

use crate::search::between;

const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";
const SECRETS_URL: &str = "https://code.thetadev.de/ThetaDev/spotify-secrets/raw/branch/main/secrets/secretDict.json";
/// Used when the secrets list can't be fetched (SpotAPI's fallback, version 61).
const FALLBACK_SECRET: (u32, &[u8]) = (
    61,
    &[44, 55, 47, 42, 70, 40, 34, 114, 76, 74, 50, 111, 120, 97, 75, 76, 94, 102, 43, 69, 49, 120, 118, 80, 64, 78],
);
/// The largest playlist page the pathfinder API serves.
const PAGE: usize = 343;
/// Liked Songs and the library come in smaller pages.
const LIBRARY_PAGE: usize = 50;
const CDN: &str = "https://open.spotifycdn.com/cdn/build/web-player/";
/// The persisted queries this reads, found in the web player's bundle.
const OPERATIONS: [&str; 4] = ["fetchPlaylist", "fetchLibraryTracks", "libraryV3", "profileAttributes"];
/// Where the query hashes are cached, so a new bundle (several MB) is read once per web-player release.
const HASH_CACHE: &str = "spotify_queries.json";
/// The tokens last about an hour: a client is reused for this long.
const MAX_AGE: Duration = Duration::from_secs(25 * 60);
/// How many pages are asked for at once.
const AT_ONCE: usize = 6;
/// The app tells these apart by the start of the message.
const EXPIRED: &str = "Tu sesión de Spotify venció: vuelve a iniciar sesión";

#[derive(Clone, Default, serde::Serialize, serde::Deserialize)]
struct Hashes {
    /// The bundle they were read from.
    bundle: String,
    ops: BTreeMap<String, String>,
}

#[derive(Clone)]
struct Client {
    http: reqwest::Client,
    access_token: String,
    client_token: String,
    client_version: String,
    hashes: Hashes,
}

struct Track {
    title: String,
    artist: String,
}

struct Entry {
    /// Empty for Liked Songs.
    id: String,
    liked: bool,
    name: String,
    owner: String,
    count: Option<usize>,
}

impl Entry {
    fn json(&self) -> Value {
        json!({"id": self.id, "liked": self.liked, "name": self.name, "owner": self.owner, "count": self.count})
    }
}

static CLIENT: Mutex<Option<(String, Instant, Client)>> = Mutex::new(None);

/// A client for this sign-in (`sp_dc`, or none for anonymous), reused while its tokens last.
async fn client(sp_dc: Option<&str>, dir: &str) -> Result<Client> {
    let key = sp_dc.unwrap_or_default().to_owned();
    let cached = CLIENT.lock().unwrap().as_ref().filter(|c| c.0 == key && c.1.elapsed() < MAX_AGE).map(|c| c.2.clone());
    if let Some(c) = cached {
        return Ok(c);
    }
    let fresh = Client::connect(sp_dc, dir).await?;
    *CLIENT.lock().unwrap() = Some((key, Instant::now(), fresh.clone()));
    Ok(fresh)
}

/// What the app asks for. `op` is `account`, `liked`, `playlist` (with `id`) or `link` (with `link`).
/// `sp_dc` is the signed-in cookie, when there is one; `dir` is where the query hashes are cached.
pub async fn handle(request: &Value) -> Result<Value> {
    let sp_dc = request["sp_dc"].as_str().filter(|s| !s.is_empty());
    let dir = request["dir"].as_str().unwrap_or_default();
    match request["op"].as_str().unwrap_or_default() {
        "account" => client(Some(sp_dc.ok_or_else(|| anyhow!(EXPIRED))?), dir).await?.account().await,
        "liked" => client(Some(sp_dc.ok_or_else(|| anyhow!(EXPIRED))?), dir).await?.liked().await,
        "playlist" => {
            let id = request["id"].as_str().context("missing playlist id")?;
            client(sp_dc, dir).await?.playlist(id).await
        }
        "link" => {
            let id = parse_link(request["link"].as_str().unwrap_or_default())?;
            client(sp_dc, dir).await?.playlist(&id).await
        }
        other => bail!("unknown Spotify request: {other}"),
    }
}

/// An open.spotify.com playlist link, a `spotify:playlist:` URI, or a bare id.
fn parse_link(link: &str) -> Result<String> {
    let link = link.trim();
    let id = if let Some(rest) = link.strip_prefix("spotify:playlist:") {
        rest
    } else if let Some((_, rest)) = link.split_once("://") {
        let (host, path) = rest.split_once('/').unwrap_or((rest, ""));
        ensure!(matches!(host, "open.spotify.com" | "www.open.spotify.com"), "No es un enlace de Spotify");
        let path = path.split(['?', '#']).next().unwrap_or("");
        let parts: Vec<&str> = path.split('/').filter(|p| !p.is_empty() && !p.starts_with("intl-")).collect();
        match parts[..] {
            ["playlist", id] => id,
            _ => bail!("No es un enlace de playlist de Spotify"),
        }
    } else {
        link
    };
    ensure!(id.len() == 22 && id.bytes().all(|b| b.is_ascii_alphanumeric()), "No es un enlace de playlist de Spotify");
    Ok(id.to_owned())
}

impl Client {
    /// `sp_dc` signs in as the user it belongs to; `None` is anonymous.
    async fn connect(sp_dc: Option<&str>, dir: &str) -> Result<Self> {
        let http = reqwest::Client::builder().user_agent(UA).connect_timeout(Duration::from_secs(8)).timeout(Duration::from_secs(25)).build()?;

        let resp = http.get("https://open.spotify.com").send().await?.error_for_status()?;
        let device_id = resp
            .headers()
            .get_all("set-cookie")
            .iter()
            .filter_map(|v| v.to_str().ok()?.strip_prefix("sp_t=")?.split(';').next().map(str::to_owned))
            .next()
            .unwrap_or_default();
        let html = resp.text().await?;

        let config = between(&html, r#"<script id="appServerConfig" type="text/plain">"#, "</script>").context("open.spotify.com no trae appServerConfig")?;
        let config: Value = serde_json::from_slice(&base64::engine::general_purpose::STANDARD.decode(config.trim())?)?;
        let client_version = config["clientVersion"].as_str().context("appServerConfig no trae clientVersion")?.to_owned();
        let bundle = script_srcs(&html).find(|s| s.contains("web-player/web-player") && s.ends_with(".js")).context("open.spotify.com no trae el paquete del reproductor")?.to_owned();

        let (token, hashes) = tokio::try_join!(access_token(&http, sp_dc, &device_id), query_hashes(&http, &bundle, dir))?;
        let (access_token, client_id) = token;
        let client_token = client_token(&http, &client_version, &client_id, &device_id).await?;
        Ok(Self { http, access_token, client_token, client_version, hashes })
    }

    fn hash(&self, operation: &str) -> Result<&str> {
        self.hashes.ops.get(operation).map(String::as_str).ok_or_else(|| anyhow!("no encontré la consulta {operation} de Spotify"))
    }

    /// One persisted GraphQL query, retried on server errors and rate limits.
    async fn query(&self, operation: &str, variables: Value) -> Result<Value> {
        let extensions = json!({"persistedQuery": {"version": 1, "sha256Hash": self.hash(operation)?}});
        let mut tries = 0;
        loop {
            let resp = self
                .http
                .post("https://api-partner.spotify.com/pathfinder/v1/query")
                .query(&[("operationName", operation), ("variables", &variables.to_string()), ("extensions", &extensions.to_string())])
                .bearer_auth(&self.access_token)
                .header("Client-Token", &self.client_token)
                .header("Spotify-App-Version", &self.client_version)
                .header("Accept-Language", "en")
                .header("Content-Length", "0")
                .send()
                .await;
            tries += 1;
            match resp.and_then(|r| r.error_for_status()) {
                Ok(r) => return Ok(r.json().await?),
                Err(e) if tries < 3 && e.status().is_none_or(|s| s.is_server_error() || s.as_u16() == 429) => {
                    tokio::time::sleep(Duration::from_millis(500 * tries)).await;
                }
                Err(e) => return Err(e).with_context(|| format!("falló la consulta {operation} de Spotify")),
            }
        }
    }

    /// The signed-in user's name and their playlists, Liked Songs first.
    async fn account(&self) -> Result<Value> {
        let (profile, library) = tokio::join!(self.query("profileAttributes", json!({})), self.library());
        let name = profile.ok().and_then(|p| p["data"]["me"]["profile"]["name"].as_str().map(str::to_owned)).unwrap_or_default();
        // The Web API lists the same playlists if the library query ever changes shape.
        let mut library = match library {
            Ok(l) if !l.is_empty() => l,
            other => {
                if let Err(e) = &other {
                    log::warn!("spotify libraryV3: {e:#}; trying the Web API");
                }
                match self.web_api_playlists().await {
                    Ok(l) => l,
                    Err(e) => {
                        log::warn!("spotify /me/playlists: {e:#}");
                        other?
                    }
                }
            }
        };
        if !library.iter().any(|e| e.liked) {
            let count = self
                .query("fetchLibraryTracks", json!({"offset": 0, "limit": 1}))
                .await
                .ok()
                .and_then(|b| b["data"]["me"]["library"]["tracks"]["totalCount"].as_u64())
                .map(|c| c as usize);
            library.insert(0, Entry { id: String::new(), liked: true, name: "Canciones favoritas".into(), owner: String::new(), count });
        }
        Ok(json!({"name": name, "library": library.iter().map(Entry::json).collect::<Vec<_>>()}))
    }

    async fn web_api_playlists(&self) -> Result<Vec<Entry>> {
        let mut out = Vec::new();
        let mut url = Some("https://api.spotify.com/v1/me/playlists?limit=50".to_owned());
        while let Some(u) = url.take() {
            let page: Value = self.http.get(&u).bearer_auth(&self.access_token).send().await?.error_for_status()?.json().await?;
            for p in page["items"].as_array().into_iter().flatten() {
                let (Some(id), Some(name)) = (p["id"].as_str(), p["name"].as_str()) else { continue };
                out.push(Entry {
                    id: id.to_owned(),
                    liked: false,
                    name: name.trim().to_owned(),
                    owner: p["owner"]["display_name"].as_str().unwrap_or_default().to_owned(),
                    count: p["tracks"]["total"].as_u64().or(p["items"]["total"].as_u64()).map(|c| c as usize),
                });
            }
            url = page["next"].as_str().map(str::to_owned);
        }
        Ok(out)
    }

    async fn library(&self) -> Result<Vec<Entry>> {
        let first = self.library_page(0).await?;
        let total = first["totalCount"].as_u64().unwrap_or(0) as usize;
        let mut items: Vec<Value> = first["items"].as_array().cloned().unwrap_or_default();
        let offsets: Vec<usize> = (LIBRARY_PAGE..total).step_by(LIBRARY_PAGE).collect();
        let pages = fetch_pages(offsets, |offset| {
            let me = self.clone();
            async move { me.library_page(offset).await }
        })
        .await?;
        for (_, mut p) in pages {
            if let Value::Array(more) = p["items"].take() {
                items.extend(more);
            }
        }
        Ok(items.iter().filter_map(|i| library_entry(&i["item"])).collect())
    }

    async fn library_page(&self, offset: usize) -> Result<Value> {
        let variables = json!({
            "filters": ["Playlists"], "order": null, "textFilter": null, "features": ["LIKED_SONGS"],
            "limit": LIBRARY_PAGE, "offset": offset, "flatten": true, "folderUri": null,
            "includeFoldersWhenFlattening": true,
        });
        let body = self.query("libraryV3", variables).await?;
        let lib = body["data"]["me"]["libraryV3"].clone();
        ensure!(lib.is_object(), EXPIRED);
        Ok(lib)
    }

    async fn playlist_page(&self, id: &str, offset: usize, limit: usize) -> Result<Value> {
        let variables = json!({"uri": format!("spotify:playlist:{id}"), "offset": offset, "limit": limit, "enableWatchFeedEntrypoint": false});
        let body = self.query("fetchPlaylist", variables).await?;
        let playlist = &body["data"]["playlistV2"];
        if playlist.is_null() || playlist["__typename"] == "NotFound" {
            bail!("Spotify no encontró la playlist (¿es privada?)");
        }
        Ok(playlist.clone())
    }

    async fn liked_page(&self, offset: usize) -> Result<Value> {
        let body = self.query("fetchLibraryTracks", json!({"offset": offset, "limit": LIBRARY_PAGE})).await?;
        let tracks = &body["data"]["me"]["library"]["tracks"];
        ensure!(tracks.is_object(), EXPIRED);
        Ok(tracks.clone())
    }

    /// The signed-in user's Liked Songs: the first page for the total, then the rest a few at once.
    async fn liked(&self) -> Result<Value> {
        let first = self.liked_page(0).await?;
        let mut items: Vec<Value> = first["items"].as_array().cloned().unwrap_or_default();
        let total = (first["totalCount"].as_u64().unwrap_or(0) as usize).max(items.len());
        let offsets: Vec<usize> = (LIBRARY_PAGE..total).step_by(LIBRARY_PAGE).collect();
        let pages = fetch_pages(offsets, |offset| {
            let me = self.clone();
            async move { me.liked_page(offset).await }
        })
        .await?;
        for (_, mut p) in pages {
            if let Value::Array(page) = p["items"].take() {
                items.extend(page);
            }
        }
        to_playlist("Canciones favoritas".to_owned(), &items)
    }

    /// The whole playlist: one page for the name and total, then every other page a few at once.
    async fn playlist(&self, id: &str) -> Result<Value> {
        let first = self.playlist_page(id, 0, PAGE).await?;
        let name = first["name"].as_str().map(str::trim).filter(|s| !s.is_empty()).context("Spotify no devolvió el nombre de la playlist")?.to_owned();
        let total = first["content"]["totalCount"].as_u64().unwrap_or(0) as usize;
        let mut items: Vec<Value> = first["content"]["items"].as_array().cloned().unwrap_or_default();
        let total = total.max(items.len());
        let offsets: Vec<usize> = (PAGE..total).step_by(PAGE).collect();
        let pages = fetch_pages(offsets, |offset| {
            let me = self.clone();
            let id = id.to_owned();
            async move { me.playlist_page(&id, offset, PAGE).await }
        })
        .await?;
        for (_, page) in pages {
            items.extend(page["content"]["items"].as_array().cloned().unwrap_or_default());
        }
        to_playlist(name, &items)
    }
}

/// Fetches the pages at `offsets`, [`AT_ONCE`] at a time, and returns them in order.
async fn fetch_pages<F, Fut>(offsets: Vec<usize>, fetch: F) -> Result<Vec<(usize, Value)>>
where
    F: Fn(usize) -> Fut,
    Fut: std::future::Future<Output = Result<Value>> + Send + 'static,
{
    let mut out = Vec::new();
    for batch in offsets.chunks(AT_ONCE) {
        let mut set = tokio::task::JoinSet::new();
        for &offset in batch {
            let pending = fetch(offset);
            set.spawn(async move { (offset, pending.await) });
        }
        while let Some(done) = set.join_next().await {
            let (offset, page) = done?;
            out.push((offset, page?));
        }
    }
    out.sort_by_key(|(offset, _)| *offset);
    Ok(out)
}

fn library_entry(item: &Value) -> Option<Entry> {
    let data = if item["data"].is_object() { &item["data"] } else { item };
    match data["__typename"].as_str()? {
        "PseudoPlaylist" if data["uri"].as_str().is_some_and(|u| u.ends_with(":collection")) || data["name"] == "Liked Songs" => {
            Some(Entry { id: String::new(), liked: true, name: "Canciones favoritas".into(), owner: String::new(), count: data["count"].as_u64().map(|c| c as usize) })
        }
        "Playlist" => {
            let id = data["uri"].as_str()?.strip_prefix("spotify:playlist:")?.to_owned();
            let name = data["name"].as_str()?.trim().to_owned();
            let owner = data["ownerV2"]["data"]["name"].as_str().unwrap_or_default().to_owned();
            Some(Entry { id, liked: false, name, owner, count: None })
        }
        _ => None,
    }
}

fn to_playlist(name: String, items: &[Value]) -> Result<Value> {
    let tracks: Vec<Track> = items.iter().filter_map(parse_track).collect();
    ensure!(!tracks.is_empty(), "La lista no tiene canciones que se puedan importar");
    let skipped = items.len() - tracks.len();
    let tracks: Vec<Value> = tracks.iter().map(|t| json!({"title": t.title, "artist": t.artist})).collect();
    Ok(json!({"name": name, "tracks": tracks, "skipped": skipped}))
}

fn parse_track(item: &Value) -> Option<Track> {
    let mut track = ["itemV2", "item", "track"].iter().map(|k| &item[k]).find(|v| v.is_object()).unwrap_or(item);
    if track["data"].is_object() {
        track = &track["data"];
    }
    let title = track["name"].as_str()?.trim();
    if title.is_empty() {
        return None;
    }
    if track["__typename"] == "LocalTrack" {
        let artist = track["artistName"].as_str().unwrap_or_default().trim().to_owned();
        return Some(Track { title: title.to_owned(), artist });
    }
    let artists = track["artists"]["items"].as_array().or(track["artists"].as_array())?;
    let artists: Vec<&str> = artists.iter().filter_map(|a| a["profile"]["name"].as_str().or(a["name"].as_str())).map(str::trim).filter(|s| !s.is_empty()).collect();
    (!artists.is_empty()).then(|| Track { title: title.to_owned(), artist: artists.join(", ") })
}

async fn access_token(http: &reqwest::Client, sp_dc: Option<&str>, device_id: &str) -> Result<(String, String)> {
    let (version, secret) = totp_secret(http).await;
    let totp = totp(&secret, SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs());
    let version = version.to_string();
    let mut cookie = format!("sp_t={device_id}");
    if let Some(sp_dc) = sp_dc {
        cookie.push_str(&format!("; sp_dc={sp_dc}"));
    }
    let resp: Value = http
        .get("https://open.spotify.com/api/token")
        .query(&[("reason", "init"), ("productType", "web-player"), ("totp", &totp), ("totpServer", &totp), ("totpVer", &version)])
        .header("Cookie", cookie)
        .send()
        .await?
        .error_for_status()
        .context("Spotify no dio un token de acceso")?
        .json()
        .await?;
    // Signed in means "not anonymous": an expired sp_dc comes back anonymous.
    if sp_dc.is_some() && resp["isAnonymous"] != false {
        bail!(EXPIRED);
    }
    let token = resp["accessToken"].as_str().context("Spotify no devolvió un token de acceso")?;
    let client_id = resp["clientId"].as_str().context("Spotify no devolvió un client id")?;
    Ok((token.to_owned(), client_id.to_owned()))
}

/// The newest web-player TOTP secret, falling back to a known one.
async fn totp_secret(http: &reqwest::Client) -> (u32, Vec<u8>) {
    let fetched = async {
        let secrets: serde_json::Map<String, Value> = http.get(SECRETS_URL).timeout(Duration::from_secs(5)).send().await?.error_for_status()?.json().await?;
        let (version, list) = secrets
            .iter()
            .filter_map(|(k, v)| Some((k.parse::<u32>().ok()?, v.as_array()?)))
            .max_by_key(|(k, _)| *k)
            .ok_or_else(|| anyhow!("empty secrets list"))?;
        let bytes = list.iter().map(|n| n.as_u64().map(|n| n as u8)).collect::<Option<Vec<u8>>>().context("bad secret")?;
        Ok::<_, anyhow::Error>((version, bytes))
    };
    fetched.await.unwrap_or_else(|_: anyhow::Error| (FALLBACK_SECRET.0, FALLBACK_SECRET.1.to_vec()))
}

/// RFC 6238 TOTP (SHA-1, 30 s, 6 digits) over Spotify's obfuscated secret.
fn totp(secret: &[u8], unix: u64) -> String {
    // The key is the decimal digits of each XOR-ed byte, joined, as ASCII.
    let key: String = secret.iter().enumerate().map(|(i, b)| (b ^ ((i % 33) as u8 + 9)).to_string()).collect();
    let mut mac = Hmac::<Sha1>::new_from_slice(key.as_bytes()).expect("HMAC takes any key length");
    mac.update(&(unix / 30).to_be_bytes());
    let hash = mac.finalize().into_bytes();
    let offset = (hash[19] & 0xf) as usize;
    let code = u32::from_be_bytes(hash[offset..offset + 4].try_into().unwrap()) & 0x7fff_ffff;
    format!("{:06}", code % 1_000_000)
}

async fn client_token(http: &reqwest::Client, client_version: &str, client_id: &str, device_id: &str) -> Result<String> {
    let body = json!({"client_data": {
        "client_version": client_version,
        "client_id": client_id,
        "js_sdk_data": {"device_brand": "unknown", "device_model": "unknown", "os": "windows", "os_version": "NT 10.0", "device_id": device_id, "device_type": "computer"},
    }});
    let resp: Value = http
        .post("https://clienttoken.spotify.com/v1/clienttoken")
        .header("Accept", "application/json")
        .json(&body)
        .send()
        .await?
        .error_for_status()
        .context("Spotify no dio un client token")?
        .json()
        .await?;
    ensure!(resp["response_type"] == "RESPONSE_GRANTED_TOKEN_RESPONSE", "Spotify no dio un client token: {}", resp["response_type"]);
    Ok(resp["granted_token"]["token"].as_str().context("no client token")?.to_owned())
}

fn scan(ops: &mut BTreeMap<String, String>, text: &str) {
    for op in OPERATIONS {
        if !ops.contains_key(op)
            && let Some(h) = find_hash(text, op)
        {
            ops.insert(op.to_owned(), h);
        }
    }
}

/// The persisted-query hashes, from the cache when the bundle hasn't changed. They live in
/// the main bundle; older builds kept them in lazy chunks, so those are searched as a fallback.
async fn query_hashes(http: &reqwest::Client, bundle: &str, dir: &str) -> Result<Hashes> {
    let cache = (!dir.is_empty()).then(|| Path::new(dir).join(HASH_CACHE));
    if let Some(h) = cache.as_ref().and_then(|c| std::fs::read(c).ok()).and_then(|b| serde_json::from_slice::<Hashes>(&b).ok())
        && h.bundle == bundle
        && h.ops.contains_key("fetchPlaylist")
    {
        return Ok(h);
    }
    let js = http.get(bundle).send().await?.error_for_status()?.text().await?;
    let mut ops = BTreeMap::new();
    scan(&mut ops, &js);
    if ops.len() < OPERATIONS.len() {
        let urls = chunk_urls(&js);
        for batch in urls.chunks(8) {
            let mut set = tokio::task::JoinSet::new();
            for url in batch.iter().cloned() {
                let http = http.clone();
                set.spawn(async move { http.get(url).send().await.ok()?.text().await.ok() });
            }
            while let Some(done) = set.join_next().await {
                if let Ok(Some(text)) = done {
                    scan(&mut ops, &text);
                }
            }
            if ops.len() == OPERATIONS.len() {
                break;
            }
        }
    }
    ensure!(ops.contains_key("fetchPlaylist"), "no encontré la consulta fetchPlaylist de Spotify");
    let hashes = Hashes { bundle: bundle.to_owned(), ops };
    if let Some(cache) = cache {
        let _ = std::fs::write(cache, serde_json::to_vec(&hashes).unwrap_or_default());
    }
    Ok(hashes)
}

fn find_hash(js: &str, operation: &str) -> Option<String> {
    let hash = between(js, &format!(r#""{operation}","query",""#), "\"")?;
    (hash.len() == 64 && hash.bytes().all(|b| b.is_ascii_hexdigit())).then(|| hash.to_owned())
}

/// Lazy chunk file names, from the bundle's `{id:"name"}` and `{id:"hash"}` maps.
fn chunk_urls(js: &str) -> Vec<String> {
    let maps: Vec<Vec<(&str, &str)>> = js.match_indices('{').filter_map(|(i, _)| parse_id_map(&js[i..])).collect();
    let is_hash = |v: &str| v.len() == 8 && v.bytes().all(|b| b.is_ascii_hexdigit());
    let mut urls = Vec::new();
    for names in maps.iter().filter(|m| m.iter().any(|(_, v)| !is_hash(v))) {
        for hashes in maps.iter().filter(|m| m.iter().all(|(_, v)| is_hash(v))) {
            for (id, name) in names {
                if let Some((_, hash)) = hashes.iter().find(|(k, _)| k == id) {
                    urls.push(format!("{CDN}{name}.{hash}.js"));
                }
            }
        }
    }
    urls.sort();
    urls.dedup();
    urls
}

/// Parse a `{12:"a",34:"b"}` literal at the start of `s`.
fn parse_id_map(s: &str) -> Option<Vec<(&str, &str)>> {
    let body = &s[1..s.find('}')?];
    let mut out = Vec::new();
    for entry in body.split(',') {
        let (id, value) = entry.split_once(':')?;
        let value = value.strip_prefix('"')?.strip_suffix('"')?;
        if id.is_empty() || !id.bytes().all(|b| b.is_ascii_digit()) || value.is_empty() || value.contains('"') {
            return None;
        }
        out.push((id, value));
    }
    (out.len() > 1).then_some(out)
}

fn script_srcs(html: &str) -> impl Iterator<Item = &str> {
    html.split("<script").skip(1).filter_map(|tag| between(tag.split('>').next()?, "src=\"", "\""))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn links() {
        let id = "37i9dQZF1DXcBWIGoYBM5M";
        for link in [
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc",
            "https://open.spotify.com/intl-es/playlist/37i9dQZF1DXcBWIGoYBM5M",
            "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M",
            "37i9dQZF1DXcBWIGoYBM5M",
        ] {
            assert_eq!(parse_link(link).unwrap(), id, "{link}");
        }
        assert!(parse_link("https://evil.com/playlist/37i9dQZF1DXcBWIGoYBM5M").is_err());
        assert!(parse_link("https://open.spotify.com/album/37i9dQZF1DXcBWIGoYBM5M").is_err());
    }

    #[test]
    fn totp_matches_reference() {
        // Computed independently with Python's hmac, the way pyotp derives it (same as the desktop app's test).
        assert_eq!(totp(FALLBACK_SECRET.1, 1_699_999_980), "371599");
        assert_eq!(totp(FALLBACK_SECRET.1, 1_700_000_009), "371599");
    }

    #[test]
    fn id_maps() {
        let js = r#"x={1:"a",2:"b"};y={1:"0123abcd",2:"deadbeef"};"#;
        assert_eq!(chunk_urls(js), vec![format!("{CDN}a.0123abcd.js"), format!("{CDN}b.deadbeef.js")]);
    }
}
