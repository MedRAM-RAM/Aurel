//! Lists of movies and series from Cinemeta (free, no key), keyed by IMDb id.

use serde::Deserialize;
use std::collections::HashMap;
use std::sync::Mutex;
use web_time::{Duration, Instant};

const BASE: &str = "https://v3-cinemeta.strem.io";

#[derive(Clone, Debug, PartialEq)]
pub struct Title {
    pub imdb: String,
    pub kind: Kind,
    pub name: String,
    pub poster: Option<String>,
    pub background: Option<String>,
    pub year: String,
    pub rating: String,
    pub genres: Vec<String>,
    pub description: String,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Kind {
    Movie,
    Series,
}

impl Kind {
    pub fn path(self) -> &'static str {
        match self {
            Kind::Movie => "movie",
            Kind::Series => "series",
        }
    }
}

#[derive(Deserialize)]
struct Page {
    #[serde(default)]
    metas: Vec<Meta>,
}

#[derive(Deserialize)]
struct Meta {
    #[serde(default)]
    id: String,
    #[serde(default)]
    imdb_id: Option<String>,
    #[serde(default)]
    name: String,
    poster: Option<String>,
    background: Option<String>,
    #[serde(default, rename = "releaseInfo")]
    release_info: Option<String>,
    #[serde(default, rename = "imdbRating")]
    imdb_rating: Option<String>,
    #[serde(default)]
    genres: Vec<String>,
    #[serde(default)]
    description: Option<String>,
}

fn cache() -> &'static Mutex<HashMap<String, (Instant, Vec<Title>)>> {
    static C: std::sync::OnceLock<Mutex<HashMap<String, (Instant, Vec<Title>)>>> = std::sync::OnceLock::new();
    C.get_or_init(|| Mutex::new(HashMap::new()))
}

pub fn clear_cache() {
    cache().lock().unwrap().clear();
}

/// A Cinemeta catalog: `top`, `imdbRating` or `year`, with an optional extra like `genre=Action`.
pub async fn catalog(kind: Kind, catalog: &str, extra: Option<&str>) -> Result<Vec<Title>, String> {
    let path = match extra {
        Some(e) => format!("{}/{}/{}", kind.path(), catalog, e),
        None => format!("{}/{}", kind.path(), catalog),
    };
    if let Some((at, list)) = cache().lock().unwrap().get(&path) {
        if at.elapsed() < Duration::from_secs(30 * 60) {
            return Ok(list.clone());
        }
    }
    let url = format!("{BASE}/catalog/{path}.json");
    let page: Page = super::http().get(&url).send().await.map_err(|e| e.to_string())?
        .json().await.map_err(|e| e.to_string())?;
    let list: Vec<Title> = page.metas.into_iter().filter_map(|m| {
        let id = m.imdb_id.filter(|s| s.starts_with("tt")).unwrap_or(m.id);
        if !id.starts_with("tt") {
            return None;
        }
        Some(Title {
            imdb: id,
            kind,
            name: m.name,
            poster: m.poster.filter(|s| !s.is_empty()),
            background: m.background.filter(|s| !s.is_empty()),
            year: m.release_info.unwrap_or_default(),
            rating: m.imdb_rating.unwrap_or_default(),
            genres: m.genres,
            description: m.description.unwrap_or_default(),
        })
    }).collect();
    cache().lock().unwrap().insert(path, (Instant::now(), list.clone()));
    Ok(list)
}

pub async fn search(kind: Kind, query: &str) -> Result<Vec<Title>, String> {
    let q = urlencoding::encode(query.trim()).into_owned();
    catalog(kind, "top", Some(&format!("search={q}"))).await
}
