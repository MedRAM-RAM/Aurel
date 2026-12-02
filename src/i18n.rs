//! English and Arabic texts. The language follows the phone (read from the WebView at start).

use std::sync::atomic::{AtomicBool, Ordering};

static ARABIC: AtomicBool = AtomicBool::new(false);

pub fn set_language(tag: &str) {
    ARABIC.store(tag.to_ascii_lowercase().starts_with("ar"), Ordering::Relaxed);
}

pub fn is_rtl() -> bool {
    ARABIC.load(Ordering::Relaxed)
}

/// The Arabic text for an English one; the English text itself when there is none.
pub fn t(en: &'static str) -> &'static str {
    if !is_rtl() {
        return en;
    }
    match en {
        "Discover" => "اكتشف",
        "Movies" => "أفلام",
        "Series" => "مسلسلات",
        "Downloads" => "التنزيلات",
        "Server" => "السيرفر",
        "All" => "الكل",
        "Search movies and series" => "ابحث عن أفلام ومسلسلات",
        "Popular movies" => "أفلام رائجة",
        "Popular series" => "مسلسلات رائجة",
        "New movies" => "أفلام جديدة",
        "New series" => "مسلسلات جديدة",
        "Top rated movies" => "الأفلام الأعلى تقييمًا",
        "Top rated series" => "المسلسلات الأعلى تقييمًا",
        "Action" => "أكشن",
        "Comedy" => "كوميديا",
        "Animation" => "رسوم متحركة",
        "Drama" => "دراما",
        "Crime" => "جريمة",
        "Sci-Fi" => "خيال علمي",
        "Horror" => "رعب",
        "Movie" => "فيلم",
        "Add to library" => "أضف إلى المكتبة",
        "In your library" => "في مكتبتك",
        "Downloading" => "جاري التنزيل",
        "Added. It will download automatically." => "تمت الإضافة، وسيبدأ التنزيل تلقائيًا.",
        "Could not load the lists" => "تعذّر تحميل القوائم",
        "Check the internet connection and try again." => "تحقّق من الاتصال بالإنترنت وحاول مجددًا.",
        "Retry" => "إعادة المحاولة",
        "Close" => "إغلاق",
        "Connect a server" => "اربط سيرفرًا",
        "Open Aurel Server on the phone that runs your services, then paste its pairing link here."
            => "افتح Aurel Server على الهاتف الذي يشغّل خدماتك، ثم الصق رابط الاقتران هنا.",
        "Pairing link" => "رابط الاقتران",
        "Connect" => "اربط",
        "Connected" => "متصل",
        "Not reachable" => "غير متاح",
        "Disconnect" => "قطع الاتصال",
        "This link is not valid." => "هذا الرابط غير صالح.",
        "The server did not answer. Check that it is on and on the same network." =>
            "لم يردّ السيرفر. تأكّد أنه يعمل وعلى نفس الشبكة.",
        "Connect a server to add titles." => "اربط سيرفرًا لتتمكّن من الإضافة.",
        "Nothing here yet" => "لا شيء هنا بعد",
        "Titles you add from Discover show up here." => "ما تضيفه من «اكتشف» يظهر هنا.",
        "No downloads right now" => "لا توجد تنزيلات الآن",
        "Which episodes?" => "أي الحلقات؟",
        "Whole series" => "المسلسل كاملًا",
        "Every season, past and future." => "كل المواسم، السابقة والقادمة.",
        "Latest season" => "آخر موسم",
        "Only the most recent season." => "آخر موسم صدر فقط.",
        "Future episodes" => "الحلقات القادمة",
        "Nothing now; new episodes as they air." => "لا شيء الآن، والحلقات الجديدة عند صدورها.",
        "Missing episodes" => "الحلقات الناقصة",
        "Episodes you do not have yet." => "الحلقات التي لا تملكها بعد.",
        "First season" => "الموسم الأول",
        "Start from the beginning." => "ابدأ من البداية.",
        "Choose seasons" => "اختر المواسم",
        "Pick the seasons to download." => "اختر المواسم التي تريد تنزيلها.",
        "Season" => "الموسم",
        "Specials" => "حلقات خاصة",
        "Add series" => "أضف المسلسل",
        "Looking up the series…" => "جارٍ البحث عن المسلسل…",
        "Paused" => "متوقف",
        "Seeding" => "يُشارك",
        "Waiting" => "في الانتظار",
        "Done" => "اكتمل",
        "left" => "متبقٍّ",
        "Refresh" => "تحديث",
        _ => en,
    }
}
