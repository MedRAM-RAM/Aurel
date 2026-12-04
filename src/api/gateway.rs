//! Talking to Aurel Server through its gateway (`/<key>/radarr/...`, `/<key>/sonarr/...`,
//! `/<key>/transmission`). The services' own keys stay on the server.

use super::cinemeta::{Kind, Title};
use crate::state::Pairing;
use serde_json::{json, Value};
use std::collections::HashMap;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LibState {
    Wanted,
    Available,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Item {
    pub id: i64,
    pub imdb: String,
    pub name: String,
    pub year: i64,
    pub poster: Option<String>,
    pub state: LibState,
    /// Series: share of episodes on disk, 0..=100.
    pub percent: f64,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Torrent {
    pub id: i64,
    pub name: String,
    pub percent: f64,
    pub rate_down: i64,
    pub eta: i64,
    pub status: i64,
    pub size: i64,
}

/// How much of a series to download (Sonarr's monitor types, plus a hand-picked set of seasons).
#[derive(Clone, Debug, PartialEq)]
pub enum Monitor {
    All,
    LatestSeason,
    Future,
    Missing,
    FirstSeason,
    Seasons(Vec<i64>),
}

#[derive(Clone, PartialEq)]
pub struct Gateway {
    base: String,
}

impl Gateway {
    pub fn new(p: &Pairing) -> Self {
        Gateway { base: p.base() }
    }

    async fn get(&self, path: &str) -> Result<Value, String> {
        let r = super::http().get(format!("{}{}", self.base, path)).send().await.map_err(|e| e.to_string())?;
        let code = r.status();
        let v: Value = r.json().await.unwrap_or(Value::Null);
        if !code.is_success() {
            return Err(error_text(&v, code.as_u16()));
        }
        Ok(v)
    }

    async fn put(&self, path: &str, body: &Value) -> Result<Value, String> {
        let r = super::http().put(format!("{}{}", self.base, path)).json(body).send().await.map_err(|e| e.to_string())?;
        let code = r.status();
        let v: Value = r.json().await.unwrap_or(Value::Null);
        if !code.is_success() {
            return Err(error_text(&v, code.as_u16()));
        }
        Ok(v)
    }

    async fn post(&self, path: &str, body: &Value) -> Result<Value, String> {
        let r = super::http().post(format!("{}{}", self.base, path)).json(body).send().await.map_err(|e| e.to_string())?;
        let code = r.status();
        let v: Value = r.json().await.unwrap_or(Value::Null);
        if !code.is_success() {
            return Err(error_text(&v, code.as_u16()));
        }
        Ok(v)
    }

    pub async fn ping(&self) -> Result<Value, String> {
        self.get("/ping").await
    }

    /// Everything in Radarr and Sonarr, keyed by IMDb id.
    pub async fn library(&self) -> HashMap<String, LibState> {
        let mut map = HashMap::new();
        for it in self.movies().await.unwrap_or_default().into_iter().chain(self.series().await.unwrap_or_default()) {
            if it.imdb.starts_with("tt") {
                map.insert(it.imdb, it.state);
            }
        }
        map
    }

    pub async fn movies(&self) -> Result<Vec<Item>, String> {
        let v = self.get("/radarr/movie").await?;
        Ok(v.as_array().map(|a| a.iter().map(|m| Item {
            id: m["id"].as_i64().unwrap_or(0),
            imdb: m["imdbId"].as_str().unwrap_or("").to_string(),
            name: m["title"].as_str().unwrap_or("").to_string(),
            year: m["year"].as_i64().unwrap_or(0),
            poster: poster(m),
            state: if m["hasFile"].as_bool().unwrap_or(false) { LibState::Available } else { LibState::Wanted },
            percent: if m["hasFile"].as_bool().unwrap_or(false) { 100.0 } else { 0.0 },
        }).collect()).unwrap_or_default())
    }

    pub async fn series(&self) -> Result<Vec<Item>, String> {
        let v = self.get("/sonarr/series").await?;
        Ok(v.as_array().map(|a| a.iter().map(|s| {
            let pct = s["statistics"]["percentOfEpisodes"].as_f64().unwrap_or(0.0);
            Item {
                id: s["id"].as_i64().unwrap_or(0),
                imdb: s["imdbId"].as_str().unwrap_or("").to_string(),
                name: s["title"].as_str().unwrap_or("").to_string(),
                year: s["year"].as_i64().unwrap_or(0),
                poster: poster(s),
                state: if pct >= 99.9 { LibState::Available } else { LibState::Wanted },
                percent: pct,
            }
        }).collect()).unwrap_or_default())
    }

    /// Adds a movie to Radarr (first root folder and quality profile) and starts the search.
    pub async fn add_movie(&self, t: &Title) -> Result<(), String> {
        let found = self.get(&format!("/radarr/movie/lookup?term={}", urlencoding::encode(&format!("imdb:{}", t.imdb)))).await?;
        let lookup = pick(&found, t).ok_or("Radarr could not find this movie.")?;
        let (root, profile) = self.defaults("radarr").await?;
        let mut body = lookup.clone();
        let o = body.as_object_mut().ok_or("bad lookup")?;
        o.remove("id");
        o.insert("rootFolderPath".into(), json!(root));
        o.insert("qualityProfileId".into(), json!(profile));
        o.insert("monitored".into(), json!(true));
        o.insert("minimumAvailability".into(), json!("released"));
        o.entry("tags").or_insert(json!([]));
        o.insert("addOptions".into(), json!({"searchForMovie": true, "monitor": "movieOnly"}));
        self.post("/radarr/movie", &body).await.map(|_| ())
    }

    /// Sonarr's record for a series (with its seasons), found by IMDb id, then by name.
    pub async fn lookup_series(&self, t: &Title) -> Result<Value, String> {
        let by_id = self.get(&format!("/sonarr/series/lookup?term={}", urlencoding::encode(&format!("imdb:{}", t.imdb)))).await;
        if let Ok(f) = &by_id {
            // Sonarr resolves "imdb:<id>" itself: the first answer is the series.
            if let Some(v) = pick(f, t).or_else(|| f.as_array().and_then(|a| a.first())) {
                return Ok(v.clone());
            }
        }
        let found = self.get(&format!("/sonarr/series/lookup?term={}", urlencoding::encode(&t.name))).await?;
        pick(&found, t).cloned().ok_or_else(|| "Sonarr could not find this series.".to_string())
    }

    /// Adds a looked-up series with the chosen episodes and searches for them.
    ///
    /// For picked seasons Sonarr is told to monitor nothing, and then exactly those seasons are switched on and
    /// searched: Sonarr's add options (`monitor`) would otherwise overwrite the seasons' own flags.
    pub async fn add_series(&self, lookup: &Value, monitor: &Monitor) -> Result<(), String> {
        let (root, profile) = self.defaults("sonarr").await?;
        let mut body = lookup.clone();
        let o = body.as_object_mut().ok_or("bad lookup")?;
        o.remove("id");
        o.insert("rootFolderPath".into(), json!(root));
        o.insert("qualityProfileId".into(), json!(profile));
        o.insert("seasonFolder".into(), json!(true));
        o.insert("monitored".into(), json!(true));
        o.entry("tags").or_insert(json!([]));
        let kind = match monitor {
            Monitor::All => "all",
            Monitor::LatestSeason => "lastSeason",
            Monitor::Future => "future",
            Monitor::Missing => "missing",
            Monitor::FirstSeason => "firstSeason",
            Monitor::Seasons(_) => "none",
        };
        let search = !matches!(monitor, Monitor::Future | Monitor::Seasons(_));
        o.insert("addOptions".into(), json!({
            "monitor": kind,
            "searchForMissingEpisodes": search,
            "searchForCutoffUnmetEpisodes": false,
        }));
        let created = self.post("/sonarr/series", &body).await?;
        if let Monitor::Seasons(pick) = monitor {
            let id = created["id"].as_i64().ok_or("Sonarr did not add the series.")?;
            let mut series = created.clone();
            if let Some(seasons) = series["seasons"].as_array_mut() {
                for s in seasons.iter_mut() {
                    let n = s["seasonNumber"].as_i64().unwrap_or(-1);
                    s["monitored"] = json!(pick.contains(&n));
                }
            }
            series["monitored"] = json!(true);
            self.put(&format!("/sonarr/series/{id}"), &series).await?;
            for n in pick {
                self.post("/sonarr/command", &json!({"name": "SeasonSearch", "seriesId": id, "seasonNumber": n})).await?;
            }
        }
        Ok(())
    }

    pub async fn torrents(&self) -> Result<Vec<Torrent>, String> {
        let v = self.post("/transmission", &json!({
            "method": "torrent-get",
            "arguments": {"fields": ["id", "name", "percentDone", "rateDownload", "eta", "status", "totalSize"]}
        })).await?;
        Ok(v["arguments"]["torrents"].as_array().map(|a| a.iter().map(|t| Torrent {
            id: t["id"].as_i64().unwrap_or(0),
            name: t["name"].as_str().unwrap_or("").to_string(),
            percent: t["percentDone"].as_f64().unwrap_or(0.0) * 100.0,
            rate_down: t["rateDownload"].as_i64().unwrap_or(0),
            eta: t["eta"].as_i64().unwrap_or(-1),
            status: t["status"].as_i64().unwrap_or(0),
            size: t["totalSize"].as_i64().unwrap_or(0),
        }).collect()).unwrap_or_default())
    }

    async fn defaults(&self, svc: &str) -> Result<(String, i64), String> {
        let roots = self.get(&format!("/{svc}/rootfolder")).await?;
        let root = roots.as_array().and_then(|a| a.iter().find_map(|r| r["path"].as_str().map(String::from)))
            .ok_or("No library folder is set up on the server yet.")?;
        let profiles = self.get(&format!("/{svc}/qualityprofile")).await?;
        let profile = profiles.as_array().and_then(|a| a.iter().find_map(|p| p["id"].as_i64()))
            .ok_or("No quality profile on the server.")?;
        Ok((root, profile))
    }
}

fn pick<'a>(arr: &'a Value, t: &Title) -> Option<&'a Value> {
    let a = arr.as_array()?;
    a.iter().find(|x| x["imdbId"].as_str() == Some(t.imdb.as_str())).or_else(|| {
        a.iter().find(|x| {
            x["title"].as_str().map(|n| n.eq_ignore_ascii_case(&t.name)).unwrap_or(false)
                && t.year.starts_with(&x["year"].as_i64().unwrap_or(0).to_string())
        })
    }).or_else(|| if t.kind == Kind::Movie { a.first() } else { None })
}

fn poster(v: &Value) -> Option<String> {
    v["images"].as_array()?.iter()
        .find(|i| i["coverType"].as_str() == Some("poster"))
        .and_then(|i| i["remoteUrl"].as_str())
        .map(|s| s.replacen("http://", "https://", 1))
}

fn error_text(v: &Value, code: u16) -> String {
    if let Some(m) = v.as_array().and_then(|a| a.first()).and_then(|e| e["errorMessage"].as_str()) {
        return m.to_string();
    }
    if let Some(m) = v["message"].as_str().or(v["error"].as_str()) {
        return m.to_string();
    }
    match code {
        502 | 503 => "The service is not running on the server.".into(),
        404 => "The server refused the pairing key. Pair again.".into(),
        _ => format!("Server answered {code}"),
    }
}


#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::cinemeta::Kind;

    fn title(kind: Kind, imdb: &str, name: &str, year: &str) -> Title {
        Title {
            imdb: imdb.into(),
            kind,
            name: name.into(),
            poster: None,
            background: None,
            year: year.into(),
            rating: String::new(),
            genres: Vec::new(),
            description: String::new(),
        }
    }

    #[test]
    fn lookup_prefers_exact_imdb_id() {
        let wanted = title(Kind::Series, "tt1234567", "A Show", "2020");
        let data = json!([
            {"imdbId": "tt7654321", "title": "Other Show", "year": 2020},
            {"imdbId": "tt1234567", "title": "A Show", "year": 2020}
        ]);
        assert_eq!(pick(&data, &wanted).unwrap()["imdbId"], "tt1234567");
    }

    #[test]
    fn lookup_falls_back_to_case_insensitive_title_and_year() {
        let wanted = title(Kind::Series, "tt1234567", "A SHOW", "2020–2024");
        let data = json!([
            {"imdbId": "tt0000001", "title": "A Show", "year": 2019},
            {"imdbId": "tt0000002", "title": "a show", "year": 2020}
        ]);
        assert_eq!(pick(&data, &wanted).unwrap()["imdbId"], "tt0000002");
    }

    #[test]
    fn lookup_does_not_choose_an_unrelated_series() {
        let wanted = title(Kind::Series, "tt1234567", "Missing Show", "2020");
        let data = json!([{"imdbId": "tt7654321", "title": "Other Show", "year": 2020}]);
        assert!(pick(&data, &wanted).is_none());
    }

    #[test]
    fn movie_lookup_keeps_first_result_as_last_resort() {
        let wanted = title(Kind::Movie, "tt1234567", "Missing Movie", "2020");
        let data = json!([{"imdbId": "tt7654321", "title": "Other Movie", "year": 2019}]);
        assert_eq!(pick(&data, &wanted).unwrap()["imdbId"], "tt7654321");
    }

    #[test]
    fn poster_urls_are_upgraded_to_https() {
        let data = json!({"images": [
            {"coverType": "banner", "remoteUrl": "http://example.test/banner.jpg"},
            {"coverType": "poster", "remoteUrl": "http://example.test/poster.jpg"}
        ]});
        assert_eq!(poster(&data).as_deref(), Some("https://example.test/poster.jpg"));
    }

    #[test]
    fn server_errors_use_service_and_pairing_messages() {
        assert!(error_text(&Value::Null, 503).contains("not running"));
        assert!(error_text(&Value::Null, 404).contains("Pair again"));
        assert_eq!(error_text(&json!({"message": "Denied"}), 401), "Denied");
        assert_eq!(error_text(&json!([{"errorMessage": "Bad API key"}]), 400), "Bad API key");
    }
}
