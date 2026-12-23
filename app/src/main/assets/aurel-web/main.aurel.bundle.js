/*
 * Aurel watch page. Served by the Aurel Server app at http://<phone>:8097/k/<key>/ and shown inside the Jellyfin
 * Android app (or any browser). Every Jellyfin call goes to the same address; the app's gateway signs it as the
 * link's user, so this page never holds a Jellyfin token.
 */
(function () {
  'use strict';
  if (window.__aurelWeb) return;
  window.__aurelWeb = true;

  var BASE = location.pathname.replace(/\/index\.html$/i, '/').replace(/\/web\/?$/i, '/').replace(/\/+$/, '');
  var TICKS = 10000000;
  var S = { user: null, server: null, views: [] };

  // ------------------------------------------------------------------ text

  var T = {
    en: {
      'nav.home': 'Home', 'nav.search': 'Search', 'nav.discover': 'Request', 'nav.downloads': 'Downloads', 'nav.me': 'Me',
      'home.resume': 'Continue watching', 'home.next': 'Next up', 'home.latest': 'Latest in {name}', 'home.libraries': 'Libraries',
      'home.favorites': 'Favorites', 'home.new': 'New', 'home.empty.t': 'Your library is empty',
      'home.empty.d': 'Request a movie or a series and it will appear here once it has downloaded.',
      'act.play': 'Play', 'act.resume': 'Resume', 'act.restart': 'From the start', 'act.trailer': 'Trailer', 'act.fav': 'Favorite',
      'act.played': 'Watched', 'act.info': 'Details', 'act.request': 'Request', 'act.requested': 'Requested',
      'act.inlib': 'In your library', 'act.more': 'Load more', 'act.seeall': 'See all', 'act.retry': 'Retry', 'act.close': 'Close',
      'act.back': 'Back', 'act.menu': 'Audio and subtitles', 'act.playall': 'Play season',
      'lbl.version': 'Version', 'lbl.audio': 'Audio', 'lbl.subs': 'Subtitles', 'lbl.off': 'Off', 'lbl.episodes': 'Episodes',
      'lbl.cast': 'Cast and crew', 'lbl.similar': 'More like this', 'lbl.director': 'Director', 'lbl.writers': 'Writers',
      'lbl.studios': 'Studios', 'lbl.ends': 'Ends at {t}', 'lbl.season': 'Season {n}', 'lbl.specials': 'Specials',
      'lbl.items': '{n} titles', 'lbl.filmography': 'Filmography', 'lbl.inseason': 'More from this season', 'lbl.collection': 'In this collection',
      'lbl.born': 'Born {d}', 'lbl.default': 'Default',
      'sort.label': 'Sort', 'sort.name': 'Name', 'sort.added': 'Date added', 'sort.released': 'Release date', 'sort.rating': 'Rating',
      'sort.random': 'Random', 'flt.all': 'All', 'flt.unplayed': 'Unwatched', 'flt.fav': 'Favorites',
      'search.ph': 'Search movies, series and people', 'search.lib': 'In your library', 'search.req': 'Not in your library? Request it',
      'search.none': 'Nothing found for “{q}”', 'search.hint': 'Type at least two letters.',
      'type.Movie': 'Movies', 'type.Series': 'Series', 'type.Episode': 'Episodes', 'type.Person': 'People', 'type.BoxSet': 'Collections',
      'disc.title': 'Request', 'disc.movies': 'Movies', 'disc.series': 'Series', 'disc.popular': 'Popular', 'disc.top': 'Top rated',
      'disc.new': 'New releases', 'disc.ph': 'Search for a title to request', 'disc.sent': 'Requested. It downloads on its own.',
      'disc.failed': 'Could not request: {e}', 'disc.offline': 'Requests are not available right now (Radarr / Sonarr not running).',
      'disc.note': 'Requested titles download on the server and show up in your library.',
      'dl.title': 'Downloads', 'dl.empty.t': 'Nothing downloading', 'dl.empty.d': 'Titles you request show here while they download.',
      'dl.off': 'Radarr and Sonarr are not running, so downloads cannot be shown.', 'dl.queued': 'Queued', 'dl.better': 'Waiting for better quality', 'dl.downloading': 'Downloading',
      'dl.importing': 'Adding to the library', 'dl.paused': 'Paused', 'dl.warn': 'Needs attention on the server', 'dl.left': '{t} left',
      'dl.of': '{a} of {b}',
      'me.title': 'Me', 'me.server': 'Server', 'me.lang': 'Language', 'me.player': 'Video player',
      'me.native.on': 'Videos open in the Jellyfin app’s own player.',
      'me.native.off': 'For smooth playback of every format, choose “Integrated player” in the Jellyfin app settings. Until then videos play in this page.',
      'me.web': 'Videos play in this page.', 'me.appsettings': 'Jellyfin app settings', 'me.change': 'Change server', 'me.favs': 'My favorites',
      'me.about': 'Aurel Server {v}. This page works on your home network only.',
      'err.load': 'Could not load this page.', 'err.server': 'Jellyfin is not answering. Make sure Aurel Server is running on the phone.',
      'err.link': 'This link no longer works. Get the new one from the Aurel Server app.',
      'player.error': 'This video cannot play here.', 'player.loading': 'Loading…', 'player.next': 'Next episode',
      'pl.speed': 'Speed', 'pl.quality': 'Quality', 'pl.auto': 'Auto', 'pl.fit': 'Fit', 'pl.fill': 'Fill screen', 'pl.stretch': 'Stretch',
      'pl.skipintro': 'Skip intro', 'pl.skiprecap': 'Skip recap', 'pl.skipcredits': 'Skip credits', 'pl.skippreview': 'Skip preview',
      'pl.nextin': 'Starts in {n} s', 'pl.playnow': 'Play now', 'pl.cancel': 'Cancel', 'pl.lock': 'Lock controls', 'pl.unlock': 'Unlock',
      'pl.pip': 'Picture in picture', 'pl.subsize': 'Subtitle size', 'pl.subcolor': 'Subtitle colour', 'pl.subbg': 'Subtitle background',
      'pl.subdelay': 'Subtitle delay', 'pl.bg.shadow': 'Shadow', 'pl.bg.box': 'Box', 'pl.bg.none': 'None',
      'pl.c.white': 'White', 'pl.c.yellow': 'Yellow', 'pl.c.cyan': 'Cyan', 'pl.fallback': 'Switching to a format this screen can play…',
      'ps.title': 'Player settings', 'ps.engine': 'Player', 'ps.engine.auto': 'Automatic (the Jellyfin app’s player when available)',
      'ps.engine.page': 'This page’s player', 'ps.quality': 'Maximum quality', 'ps.gestures': 'Touch gestures (double tap, swipe, hold)',
      'ps.autonext': 'Play the next episode automatically', 'ps.skip': 'Intro and credits', 'ps.skip.button': 'Show a skip button',
      'ps.skip.auto': 'Skip automatically', 'ps.skip.off': 'Do nothing', 'ps.held': 'Hold-to-speed-up rate', 'ps.sub': 'Subtitles in this page’s player',
      'ps.note': 'These settings are kept on this device.',
      'min': '{n} min', 'hmin': '{h} h {m} min',
      'toast.fav.on': 'Added to favorites', 'toast.fav.off': 'Removed from favorites', 'toast.played.on': 'Marked as watched',
      'toast.played.off': 'Marked as unwatched', 'toast.native': 'Opening the player…',
    },
    ar: {
      'nav.home': 'الرئيسية', 'nav.search': 'بحث', 'nav.discover': 'طلب', 'nav.downloads': 'التنزيلات', 'nav.me': 'حسابي',
      'home.resume': 'متابعة المشاهدة', 'home.next': 'الحلقة التالية', 'home.latest': 'أحدث ما في {name}', 'home.libraries': 'المكتبات',
      'home.favorites': 'المفضلة', 'home.new': 'جديد', 'home.empty.t': 'مكتبتك فارغة',
      'home.empty.d': 'اطلب فيلماً أو مسلسلاً وسيظهر هنا بعد انتهاء تنزيله.',
      'act.play': 'تشغيل', 'act.resume': 'استئناف', 'act.restart': 'من البداية', 'act.trailer': 'الإعلان', 'act.fav': 'مفضلة',
      'act.played': 'تمت المشاهدة', 'act.info': 'التفاصيل', 'act.request': 'اطلبه', 'act.requested': 'مطلوب',
      'act.inlib': 'في مكتبتك', 'act.more': 'عرض المزيد', 'act.seeall': 'عرض الكل', 'act.retry': 'إعادة المحاولة', 'act.close': 'إغلاق',
      'act.back': 'رجوع', 'act.menu': 'الصوت والترجمة', 'act.playall': 'تشغيل الموسم',
      'lbl.version': 'النسخة', 'lbl.audio': 'الصوت', 'lbl.subs': 'الترجمة', 'lbl.off': 'بدون', 'lbl.episodes': 'الحلقات',
      'lbl.cast': 'طاقم العمل', 'lbl.similar': 'أعمال مشابهة', 'lbl.director': 'الإخراج', 'lbl.writers': 'الكتابة',
      'lbl.studios': 'الإنتاج', 'lbl.ends': 'ينتهي {t}', 'lbl.season': 'الموسم {n}', 'lbl.specials': 'حلقات خاصة',
      'lbl.items': '{n} عنوان', 'lbl.filmography': 'الأعمال', 'lbl.inseason': 'من نفس الموسم', 'lbl.collection': 'ضمن هذه المجموعة',
      'lbl.born': 'وُلد {d}', 'lbl.default': 'الافتراضي',
      'sort.label': 'الترتيب', 'sort.name': 'الاسم', 'sort.added': 'تاريخ الإضافة', 'sort.released': 'تاريخ الإصدار', 'sort.rating': 'التقييم',
      'sort.random': 'عشوائي', 'flt.all': 'الكل', 'flt.unplayed': 'لم تُشاهد', 'flt.fav': 'المفضلة',
      'search.ph': 'ابحث عن فيلم أو مسلسل أو شخص', 'search.lib': 'في مكتبتك', 'search.req': 'غير موجود في مكتبتك؟ اطلبه',
      'search.none': 'لا نتائج لـ «{q}»', 'search.hint': 'اكتب حرفين على الأقل.',
      'type.Movie': 'أفلام', 'type.Series': 'مسلسلات', 'type.Episode': 'حلقات', 'type.Person': 'أشخاص', 'type.BoxSet': 'مجموعات',
      'disc.title': 'طلب محتوى', 'disc.movies': 'أفلام', 'disc.series': 'مسلسلات', 'disc.popular': 'الأكثر شهرة', 'disc.top': 'الأعلى تقييماً',
      'disc.new': 'إصدارات جديدة', 'disc.ph': 'ابحث عن عنوان لطلبه', 'disc.sent': 'تم الطلب، وسيُنزَّل تلقائياً.',
      'disc.failed': 'تعذر الطلب: {e}', 'disc.offline': 'الطلبات غير متاحة الآن (Radarr أو Sonarr لا يعمل).',
      'disc.note': 'العناوين المطلوبة تُنزَّل على السيرفر ثم تظهر في مكتبتك.',
      'dl.title': 'التنزيلات', 'dl.empty.t': 'لا شيء قيد التنزيل', 'dl.empty.d': 'العناوين التي تطلبها تظهر هنا أثناء تنزيلها.',
      'dl.off': 'Radarr وSonarr لا يعملان، لذلك لا يمكن عرض التنزيلات.', 'dl.queued': 'في الانتظار', 'dl.better': 'بانتظار جودة أفضل', 'dl.downloading': 'جاري التنزيل',
      'dl.importing': 'جاري الإضافة إلى المكتبة', 'dl.paused': 'متوقف مؤقتاً', 'dl.warn': 'يحتاج إلى تدخل على السيرفر', 'dl.left': 'متبقٍ {t}',
      'dl.of': '{a} من {b}',
      'me.title': 'حسابي', 'me.server': 'السيرفر', 'me.lang': 'اللغة', 'me.player': 'مشغل الفيديو',
      'me.native.on': 'تُفتح الفيديوهات في مشغل تطبيق Jellyfin نفسه.',
      'me.native.off': 'لتشغيل سلس لكل الصيغ اختر «المشغل المدمج» في إعدادات تطبيق Jellyfin. حتى ذلك الحين تُشغَّل الفيديوهات داخل هذه الصفحة.',
      'me.web': 'تُشغَّل الفيديوهات داخل هذه الصفحة.', 'me.appsettings': 'إعدادات تطبيق Jellyfin', 'me.change': 'تغيير السيرفر', 'me.favs': 'مفضلتي',
      'me.about': 'Aurel Server {v}. هذه الصفحة تعمل على شبكة المنزل فقط.',
      'err.load': 'تعذر تحميل هذه الصفحة.', 'err.server': 'Jellyfin لا يستجيب. تأكد أن Aurel Server يعمل على الهاتف.',
      'err.link': 'هذا الرابط لم يعد يعمل. خذ الرابط الجديد من تطبيق Aurel Server.',
      'player.error': 'لا يمكن تشغيل هذا الفيديو هنا.', 'player.loading': 'جاري التحميل…', 'player.next': 'الحلقة التالية',
      'pl.speed': 'السرعة', 'pl.quality': 'الجودة', 'pl.auto': 'تلقائي', 'pl.fit': 'ملاءمة', 'pl.fill': 'ملء الشاشة', 'pl.stretch': 'تمديد',
      'pl.skipintro': 'تخطي المقدمة', 'pl.skiprecap': 'تخطي الملخص', 'pl.skipcredits': 'تخطي الخاتمة', 'pl.skippreview': 'تخطي العرض المسبق',
      'pl.nextin': 'تبدأ بعد {n} ث', 'pl.playnow': 'شغّلها الآن', 'pl.cancel': 'إلغاء', 'pl.lock': 'قفل الأزرار', 'pl.unlock': 'فتح القفل',
      'pl.pip': 'نافذة عائمة', 'pl.subsize': 'حجم الترجمة', 'pl.subcolor': 'لون الترجمة', 'pl.subbg': 'خلفية الترجمة',
      'pl.subdelay': 'تأخير الترجمة', 'pl.bg.shadow': 'ظل', 'pl.bg.box': 'مربع', 'pl.bg.none': 'بدون',
      'pl.c.white': 'أبيض', 'pl.c.yellow': 'أصفر', 'pl.c.cyan': 'سماوي', 'pl.fallback': 'التبديل إلى صيغة تستطيع هذه الشاشة تشغيلها…',
      'ps.title': 'إعدادات المشغل', 'ps.engine': 'المشغل', 'ps.engine.auto': 'تلقائي (مشغل تطبيق Jellyfin إن وُجد)',
      'ps.engine.page': 'مشغل هذه الصفحة', 'ps.quality': 'أعلى جودة', 'ps.gestures': 'إيماءات اللمس (نقر مزدوج، سحب، ضغط مطوّل)',
      'ps.autonext': 'تشغيل الحلقة التالية تلقائياً', 'ps.skip': 'المقدمة والخاتمة', 'ps.skip.button': 'إظهار زر التخطي',
      'ps.skip.auto': 'تخطٍّ تلقائي', 'ps.skip.off': 'لا شيء', 'ps.held': 'سرعة الضغط المطوّل', 'ps.sub': 'الترجمة في مشغل هذه الصفحة',
      'ps.note': 'تُحفظ هذه الإعدادات على هذا الجهاز.',
      'min': '{n} د', 'hmin': '{h} س {m} د',
      'toast.fav.on': 'أُضيف إلى المفضلة', 'toast.fav.off': 'أُزيل من المفضلة', 'toast.played.on': 'عُلِّم كمُشاهَد',
      'toast.played.off': 'عُلِّم كغير مُشاهَد', 'toast.native': 'جاري فتح المشغل…',
    },
  };

  var lang = (function () {
    try { var l = localStorage.getItem('aurel_lang'); if (l === 'ar' || l === 'en') return l; } catch (_) {}
    return (navigator.language || '').toLowerCase().indexOf('ar') === 0 ? 'ar' : 'en';
  })();

  function t(k, vars) {
    var s = (T[lang] && T[lang][k]) || T.en[k] || k;
    if (vars) Object.keys(vars).forEach(function (v) { s = s.split('{' + v + '}').join(vars[v]); });
    return s;
  }

  function applyLang() {
    document.documentElement.lang = lang;
    document.documentElement.dir = lang === 'ar' ? 'rtl' : 'ltr';
  }

  // ------------------------------------------------------------------ DOM helpers

  var ICONS = {
    home: '<path d="M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z"/>',
    search: '<circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/>',
    compass: '<circle cx="12" cy="12" r="9"/><path d="m15.5 8.5-2 5-5 2 2-5z"/>',
    download: '<path d="M12 4v11m0 0 4.5-4.5M12 15l-4.5-4.5M5 20h14"/>',
    user: '<circle cx="12" cy="8" r="4"/><path d="M4 21c1.5-4 4.5-6 8-6s6.5 2 8 6"/>',
    play: '<path d="M7 4.5v15l13-7.5z" fill="currentColor" stroke="none"/>',
    restart: '<path d="M4 4v6h6"/><path d="M5.5 15a7 7 0 1 0 1.6-7.4L4 10"/>',
    check: '<path d="m5 12.5 4.5 4.5L19 7.5"/>',
    heart: '<path d="M12 20s-7.5-4.6-7.5-10.2A4.3 4.3 0 0 1 12 7.2a4.3 4.3 0 0 1 7.5 2.6C19.5 15.4 12 20 12 20z"/>',
    heartOn: '<path d="M12 20s-7.5-4.6-7.5-10.2A4.3 4.3 0 0 1 12 7.2a4.3 4.3 0 0 1 7.5 2.6C19.5 15.4 12 20 12 20z" fill="currentColor"/>',
    back: '<path d="M15 5l-7 7 7 7"/>',
    film: '<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M7 4v16M17 4v16M3 9h4M3 15h4M17 9h4M17 15h4"/>',
    tracks: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M7 11h3M12 11h5M7 15h7M16 15h1"/>',
    close: '<path d="M6 6l12 12M18 6 6 18"/>',
    plus: '<path d="M12 5v14M5 12h14"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
    next: '<path d="M6 5v14l9-7z" fill="currentColor" stroke="none"/><path d="M18 5v14"/>',
    expand: '<path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"/>',
    settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/>',
    pause: '<rect x="6" y="4.5" width="4" height="15" rx="1" fill="currentColor" stroke="none"/><rect x="14" y="4.5" width="4" height="15" rx="1" fill="currentColor" stroke="none"/>',
    back10: '<path d="M4 4v5h5"/><path d="M5 9a8 8 0 1 1-1 4"/><text x="12" y="16" font-size="7" font-weight="700" fill="currentColor" stroke="none" text-anchor="middle">10</text>',
    fwd10: '<path d="M20 4v5h-5"/><path d="M19 9a8 8 0 1 0 1 4"/><text x="12" y="16" font-size="7" font-weight="700" fill="currentColor" stroke="none" text-anchor="middle">10</text>',
    lock: '<rect x="5" y="11" width="14" height="9" rx="2"/><path d="M8 11V8a4 4 0 0 1 8 0v3"/>',
    unlock: '<rect x="5" y="11" width="14" height="9" rx="2"/><path d="M8 11V8a4 4 0 0 1 7.5-2"/>',
    pip: '<rect x="3" y="5" width="18" height="14" rx="2"/><rect x="12" y="12" width="6" height="4" rx="1" fill="currentColor"/>',
    aspect: '<rect x="3" y="6" width="18" height="12" rx="2"/><path d="M7 10v4M17 10v4"/>',
    speed: '<path d="M4 17a8 8 0 1 1 16 0"/><path d="m12 17 4-5"/>',
    vol: '<path d="M4 9v6h4l5 4V5L8 9z" fill="currentColor"/><path d="M16 9a4 4 0 0 1 0 6M18.5 6.5a8 8 0 0 1 0 11"/>',
    sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5 19 19M5 19l1.5-1.5M17.5 6.5 19 5"/>',
    server: '<rect x="3" y="4" width="18" height="7" rx="2"/><rect x="3" y="13" width="18" height="7" rx="2"/><path d="M7 7.5h.01M7 16.5h.01"/>',
  };

  function svg(name) {
    return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + (ICONS[name] || '') + '</svg>';
  }

  /** Builds an element. Text children are inserted as text, never as HTML; "html" is only used for the icons above. */
  function el(tag, attrs) {
    var n = document.createElement(tag);
    if (attrs) Object.keys(attrs).forEach(function (k) {
      var v = attrs[k];
      if (v == null || v === false) return;
      if (k === 'class') n.className = v;
      else if (k === 'html') n.innerHTML = v;
      else if (k.indexOf('on') === 0) n.addEventListener(k.slice(2), v);
      else if (k === 'style') n.style.cssText = v;
      else n.setAttribute(k, v === true ? '' : v);
    });
    for (var i = 2; i < arguments.length; i++) add(n, arguments[i]);
    return n;
  }
  function add(n, c) {
    if (c == null || c === false) return;
    if (Array.isArray(c)) { c.forEach(function (x) { add(n, x); }); return; }
    n.append(c.nodeType ? c : String(c));
  }
  function iconBtn(name, label, onclick, cls) {
    return el('button', { class: 'icon-btn' + (cls ? ' ' + cls : ''), type: 'button', 'aria-label': label, title: label, onclick: onclick, html: svg(name) });
  }
  function btn(text, icon, onclick, cls) {
    var b = el('button', { class: 'btn ' + (cls || 'btn-ghost'), type: 'button', onclick: onclick });
    if (icon) b.insertAdjacentHTML('beforeend', svg(icon));
    b.append(text);
    return b;
  }
  function q(o) {
    return Object.keys(o).filter(function (k) { return o[k] !== undefined && o[k] !== null && o[k] !== ''; })
      .map(function (k) { return encodeURIComponent(k) + '=' + encodeURIComponent(o[k]); }).join('&');
  }
  function hashQuery() {
    var h = location.hash, i = h.indexOf('?');
    var out = {};
    if (i < 0) return out;
    h.slice(i + 1).split('&').forEach(function (p) {
      var j = p.indexOf('=');
      if (j > 0) out[decodeURIComponent(p.slice(0, j))] = decodeURIComponent(p.slice(j + 1));
    });
    return out;
  }
  var toastTimer = 0;
  function toast(msg) {
    var old = document.querySelector('.toast');
    if (old) old.remove();
    var n = el('div', { class: 'toast', role: 'status' }, msg);
    document.body.append(n);
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { n.remove(); }, 3200);
  }
  function lazyImg(src, alt, onfail) {
    var i = el('img', { src: src, alt: alt || '', loading: 'lazy', decoding: 'async' });
    i.addEventListener('load', function () { i.classList.add('ld'); });
    i.addEventListener('error', function () { i.remove(); if (onfail) onfail(); });
    return i;
  }
  function waitFor(test, ms) {
    return new Promise(function (res) {
      var start = Date.now();
      (function tick() {
        if (test() || Date.now() - start > ms) res();
        else setTimeout(tick, 50);
      })();
    });
  }
  function fmtRuntime(ticks) {
    if (!ticks) return '';
    var m = Math.round(ticks / TICKS / 60);
    if (m < 60) return t('min', { n: m });
    return t('hmin', { h: Math.floor(m / 60), m: m % 60 });
  }
  function fmtClock(d) {
    try { return d.toLocaleTimeString(lang === 'ar' ? 'ar' : undefined, { hour: 'numeric', minute: '2-digit' }); } catch (_) { return ''; }
  }
  function fmtSize(b) {
    if (!b) return '0 MB';
    if (b >= 1e9) return (b / 1e9).toFixed(b >= 1e10 ? 0 : 1) + ' GB';
    return Math.max(1, Math.round(b / 1e6)) + ' MB';
  }
  function epCode(it) {
    if (it.ParentIndexNumber == null && it.IndexNumber == null) return '';
    return 'S' + (it.ParentIndexNumber != null ? it.ParentIndexNumber : '?') + ':E' + (it.IndexNumber != null ? it.IndexNumber : '?');
  }

  // ------------------------------------------------------------------ server calls

  function api(path, opts) {
    opts = opts || {};
    var init = { method: opts.method || 'GET', headers: { Accept: 'application/json' }, credentials: 'same-origin' };
    if (opts.body !== undefined) {
      init.headers['Content-Type'] = 'application/json';
      init.body = typeof opts.body === 'string' ? opts.body : JSON.stringify(opts.body);
    }
    return fetch(BASE + path, init).then(function (r) {
      if (!r.ok) {
        return r.text().then(function (txt) {
          var msg = 'HTTP ' + r.status;
          try { var j = JSON.parse(txt); if (j && j.error) msg = j.error; } catch (_) {}
          var e = new Error(msg);
          e.status = r.status;
          throw e;
        });
      }
      if (r.status === 204) return null;
      var ct = r.headers.get('content-type') || '';
      return ct.indexOf('json') >= 0 ? r.json() : r.text();
    });
  }
  function uid() { return S.user.Id; }
  var FIELDS = 'PrimaryImageAspectRatio,Overview,ProductionYear,Genres,CommunityRating,OfficialRating,RunTimeTicks,EndDate';

  function imgUrl(id, type, tag, o) {
    if (!id) return null;
    o = o || {};
    return BASE + '/Items/' + id + '/Images/' + type + '?' + q({ tag: tag, quality: 90, fillHeight: o.h, fillWidth: o.w });
  }
  function primaryImg(it, h) {
    if (it.ImageTags && it.ImageTags.Primary) return imgUrl(it.Id, 'Primary', it.ImageTags.Primary, { h: h });
    if (it.PrimaryImageTag) return imgUrl(it.Id, 'Primary', it.PrimaryImageTag, { h: h });
    if (it.SeriesPrimaryImageTag && it.SeriesId) return imgUrl(it.SeriesId, 'Primary', it.SeriesPrimaryImageTag, { h: h });
    return null;
  }
  function backdropImg(it, w) {
    if (it.BackdropImageTags && it.BackdropImageTags.length) return imgUrl(it.Id, 'Backdrop', it.BackdropImageTags[0], { w: w });
    if (it.ParentBackdropItemId && it.ParentBackdropImageTags && it.ParentBackdropImageTags.length)
      return imgUrl(it.ParentBackdropItemId, 'Backdrop', it.ParentBackdropImageTags[0], { w: w });
    return null;
  }
  function wideImg(it, w) {
    if (it.Type === 'Episode' && it.ImageTags && it.ImageTags.Primary) return imgUrl(it.Id, 'Primary', it.ImageTags.Primary, { w: w });
    if (it.ImageTags && it.ImageTags.Thumb) return imgUrl(it.Id, 'Thumb', it.ImageTags.Thumb, { w: w });
    if (it.ParentThumbItemId && it.ParentThumbImageTag) return imgUrl(it.ParentThumbItemId, 'Thumb', it.ParentThumbImageTag, { w: w });
    return backdropImg(it, w) || primaryImg(it, Math.round(w * 9 / 16));
  }

  // ------------------------------------------------------------------ the Jellyfin app (when the page runs inside it)

  var inApp = function () { return !!window.NativeInterface; };
  function nativePlayerOn() {
    try { return !!(window.NativePlayer && window.NativePlayer.isEnabled()); } catch (_) { return false; }
  }

  /**
   * The Jellyfin app reads the signed-in user from localStorage when the page reports its capabilities, and its
   * player then calls this same address. The token here is a placeholder: the gateway replaces it with the real one.
   */
  function registerWithApp() {
    try {
      localStorage.setItem('jellyfin_credentials', JSON.stringify({
        Servers: [{
          Id: S.server.Id, Name: S.server.ServerName, ManualAddress: location.origin + BASE, LastConnectionMode: 2,
          UserId: S.user.Id, AccessToken: 'aurel-link', DateLastAccessed: Date.now(),
        }],
      }));
    } catch (_) {}
    api('/sessions/capabilities/full', {
      method: 'POST',
      body: { PlayableMediaTypes: ['Video', 'Audio'], SupportedCommands: ['DisplayMessage'], SupportsMediaControl: false, SupportsPersistentIdentifier: true },
    }).catch(function () {});
  }

  // back button: the Jellyfin app asks the page to go back; overlays close first
  var overlays = [];
  var stack = [];
  function goBack() {
    if (overlays.length) { overlays[overlays.length - 1](); return; }
    if (stack.length > 1) { history.back(); return; }
    if (inApp() && window.NativeInterface.exitApp) window.NativeInterface.exitApp();
  }
  window.NavigationHelper = { goBack: goBack };
  window.Emby = window.Emby || {};
  window.Emby.Page = { canGoBack: function () { return overlays.length > 0 || stack.length > 1; }, back: goBack };
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && overlays.length) overlays[overlays.length - 1](); });

  function overlay(node, onClose) {
    var closed = false;
    function close() {
      if (closed) return;
      closed = true;
      var i = overlays.indexOf(close);
      if (i >= 0) overlays.splice(i, 1);
      node.remove();
      if (onClose) onClose();
    }
    overlays.push(close);
    document.body.append(node);
    return close;
  }

  // ------------------------------------------------------------------ shell and routing

  var NAV = [
    ['#/', 'home', 'nav.home'], ['#/search', 'search', 'nav.search'], ['#/discover', 'compass', 'nav.discover'],
    ['#/downloads', 'download', 'nav.downloads'], ['#/me', 'user', 'nav.me'],
  ];

  // The owner of the server may take the right to ask for titles away from a person.
  function mayAsk() { return !S.info || S.info.request !== false; }
  function tabsShown() { return NAV.filter(function (n) { return n[0] !== '#/discover' || mayAsk(); }); }

  function avatar(size) {
    var a = el('span', { class: 'avatar' }, (S.user.Name || '?').charAt(0).toUpperCase());
    if (S.user.PrimaryImageTag) {
      var i = lazyImg(BASE + '/Users/' + S.user.Id + '/Images/Primary?' + q({ tag: S.user.PrimaryImageTag, height: size || 80 }), '');
      i.addEventListener('load', function () { a.textContent = ''; a.append(i); });
    }
    return a;
  }

  function shell() {
    var root = document.getElementById('app');
    root.textContent = '';
    var nav = el('nav', { class: 'nav', 'aria-label': 'Main' }, tabsShown().map(function (n) { return el('a', { href: n[0], 'data-nav': n[0] }, t(n[2])); }));
    var top = el('header', { class: 'top' },
      el('a', { class: 'brand', href: '#/' }, el('img', { src: 'logo.svg', alt: '', width: 30, height: 30 }), 'Aurel'),
      nav,
      el('div', { class: 'top-actions' },
        el('a', { class: 'icon-btn', href: '#/search', 'aria-label': t('nav.search'), html: svg('search') }),
        el('a', { href: '#/me', 'aria-label': t('nav.me') }, avatar(80))));
    var tabs = el('nav', { class: 'tabs', 'aria-label': 'Main' }, tabsShown().map(function (n) {
      var a = el('a', { class: 'tab', href: n[0], 'data-nav': n[0], html: svg(n[1]) });
      a.append(el('span', null, t(n[2])));
      return a;
    }));
    root.append(top, el('main', { id: 'view', tabindex: '-1' }), tabs);
  }

  function markNav(h) {
    var key = '#/' + (h.replace(/^#\/?/, '').split(/[/?]/)[0] || '');
    if (key === '#/library' || key === '#/item' || key === '#/person' || key === '#/favorites') key = '#/';
    document.querySelectorAll('[data-nav]').forEach(function (a) {
      var on = a.getAttribute('data-nav') === key;
      a.classList.toggle('on', on);
      if (on) a.setAttribute('aria-current', 'page'); else a.removeAttribute('aria-current');
    });
  }

  var ROUTES = [
    [/^#\/?(\?.*)?$/, viewHome],
    [/^#\/library\/([^/?]+)/, viewLibrary],
    [/^#\/item\/([^/?]+)/, viewItem],
    [/^#\/person\/([^/?]+)/, viewPerson],
    [/^#\/search/, viewSearch],
    [/^#\/favorites/, viewFavorites],
    [/^#\/discover/, viewDiscover],
    [/^#\/downloads/, viewDownloads],
    [/^#\/me/, viewMe],
  ];
  var renderId = 0;
  var cleanup = null;
  var scrolls = {};

  function route(soft) {
    var h = location.hash || '#/';
    var back = false;
    if (!soft) {
      if (stack.length > 1 && stack[stack.length - 2] === h) { stack.pop(); back = true; }
      else if (stack[stack.length - 1] !== h) stack.push(h);
      if (stack.length > 60) stack.shift();
    }
    while (overlays.length) overlays[overlays.length - 1]();
    if (cleanup) { try { cleanup(); } catch (_) {} cleanup = null; }
    var keepY = soft ? window.scrollY : (back ? scrolls[h] || 0 : 0);
    var view = document.getElementById('view');
    view.textContent = '';
    if (!mayAsk() && /^#\/discover/.test(h)) h = '#/';
    markNav(h);
    var my = ++renderId;
    var alive = function () { return my === renderId; };
    for (var i = 0; i < ROUTES.length; i++) {
      var m = h.match(ROUTES[i][0]);
      if (!m) continue;
      Promise.resolve().then(function () { return ROUTES[i][1](view, m, alive); })
        .then(function () { if (alive() && keepY) requestAnimationFrame(function () { window.scrollTo(0, keepY); }); })
        .catch(function (e) { if (alive()) { view.textContent = ''; view.append(errorBox(e, function () { route(true); })); } });
      return;
    }
    location.replace('#/');
  }
  window.addEventListener('scroll', function () { scrolls[location.hash || '#/'] = window.scrollY; }, { passive: true });

  function errorBox(e, retry) {
    var msg = e && e.status === 404 ? t('err.load') : (e && (e.status === 503 || e.status === 502) ? t('err.server') : t('err.load'));
    return el('div', { class: 'empty' }, el('h3', null, msg), el('p', { class: 'small dim' }, e && e.message ? e.message : ''),
      retry ? el('div', { class: 'btn-row', style: 'justify-content:center;margin-top:16px' }, btn(t('act.retry'), null, retry)) : null);
  }

  // ------------------------------------------------------------------ cards and rows

  function itemHref(it) {
    if (it.Type === 'Person') return '#/person/' + it.Id;
    if (it.Type === 'CollectionFolder' || it.Type === 'UserView') return '#/library/' + it.Id;
    return '#/item/' + it.Id;
  }

  function card(it, kind, opts) {
    opts = opts || {};
    kind = kind || 'poster';
    var src = kind === 'wide' ? wideImg(it, 480) : primaryImg(it, kind === 'round' ? 200 : 360);
    var art = el('div', { class: 'art' });
    var ph = el('div', { class: 'ph' }, it.Name || '');
    if (src) art.append(lazyImg(src, '', function () { art.prepend(ph); })); else art.append(ph);
    var ud = it.UserData || {};
    if (ud.PlayedPercentage > 0 && ud.PlayedPercentage < 100) art.append(el('div', { class: 'bar' }, el('i', { style: 'width:' + ud.PlayedPercentage.toFixed(1) + '%' })));
    else if (ud.Played && kind !== 'round') art.append(el('div', { class: 'badge ok', 'aria-label': t('act.played'), html: svg('check') }));
    else if (it.Type === 'Series' && ud.UnplayedItemCount) art.append(el('div', { class: 'badge' }, String(ud.UnplayedItemCount)));
    var title = it.Name || '', sub = '';
    if (it.Type === 'Episode') { title = it.SeriesName || it.Name; sub = epCode(it) + (it.Name ? ' · ' + it.Name : ''); }
    else if (it.Type === 'Person') sub = it.Role || '';
    else if (it.ProductionYear) sub = String(it.ProductionYear) + (it.Type === 'Series' && it.EndDate ? '–' + new Date(it.EndDate).getFullYear() : '');
    if (opts.sub != null) sub = opts.sub;
    var a = el('a', { class: 'card' + (kind === 'wide' ? ' w' : kind === 'round' ? ' r' : ''), href: opts.href || itemHref(it) },
      art, el('div', { class: 't' }, title), sub ? el('div', { class: 's' }, sub) : null);
    if (opts.onclick) a.addEventListener('click', function (e) { e.preventDefault(); opts.onclick(it); });
    return a;
  }

  function section(title, body, more) {
    return el('section', { class: 'section' },
      el('div', { class: 'section-head' }, el('h2', null, title), more ? el('a', { href: more }, t('act.seeall')) : null), body);
  }
  function row(items, kind, opts) {
    return el('div', { class: 'row ' + (kind || 'poster') }, items.map(function (it) { return card(it, kind, opts); }));
  }
  function skeletonRows(n) {
    var out = [];
    for (var i = 0; i < (n || 3); i++) {
      var r = el('div', { class: 'row poster' });
      for (var j = 0; j < 8; j++) r.append(el('div', { class: 'sk', style: 'aspect-ratio:2/3' }));
      out.push(el('section', { class: 'section' }, el('div', { class: 'sk', style: 'height:20px;width:160px;margin-bottom:12px' }), r));
    }
    return out;
  }

  // ------------------------------------------------------------------ home

  function viewHome(v, m, alive) {
    v.append(el('div', { class: 'sk', style: 'height:clamp(260px,52vw,440px);border-radius:22px' }), skeletonRows(3));
    var opts = { enableImageTypes: 'Primary,Backdrop,Thumb', imageTypeLimit: 1, fields: FIELDS };
    var none = { Items: [] };
    return Promise.all([
      api('/UserItems/Resume?' + q(Object.assign({ userId: uid(), limit: 16, mediaTypes: 'Video' }, opts))).catch(function () { return none; }),
      api('/Shows/NextUp?' + q(Object.assign({ userId: uid(), limit: 16, enableResumable: false, enableRewatching: false }, opts))).catch(function () { return none; }),
      api('/UserViews?' + q({ userId: uid() })),
      api('/Items?' + q(Object.assign({ userId: uid(), filters: 'IsFavorite', recursive: true, includeItemTypes: 'Movie,Series', limit: 16, sortBy: 'DatePlayed,SortName', sortOrder: 'Descending' }, opts))).catch(function () { return none; }),
    ]).then(function (r) {
      S.views = r[2].Items || [];
      var media = S.views.filter(function (x) { return ['music', 'playlists', 'livetv', 'books', 'photos'].indexOf(x.CollectionType) < 0; });
      return Promise.all(media.map(function (lib) {
        return api('/Items/Latest?' + q(Object.assign({ userId: uid(), parentId: lib.Id, limit: 18 }, opts)))
          .then(function (items) { return { lib: lib, items: items || [] }; })
          .catch(function () { return { lib: lib, items: [] }; });
      })).then(function (latest) {
        if (!alive()) return;
        v.textContent = '';
        var resume = r[0].Items || [], next = r[1].Items || [], favs = r[3].Items || [];
        var pick = resume[0];
        if (!pick) latest.some(function (l) { pick = l.items.filter(function (x) { return backdropImg(x, 10); })[0]; return !!pick; });
        if (pick) v.append(hero(pick, resume.indexOf(pick) >= 0));
        if (resume.length) v.append(section(t('home.resume'), row(resume, 'wide')));
        if (next.length) v.append(section(t('home.next'), row(next, 'wide')));
        if (S.views.length) {
          v.append(section(t('home.libraries'), el('div', { class: 'libs' }, S.views.map(function (lib) {
            var src = primaryImg(lib, 240);
            return el('a', { class: 'lib', href: '#/library/' + lib.Id }, src ? lazyImg(src, '') : null, el('span', null, lib.Name));
          }))));
        }
        latest.forEach(function (l) { if (l.items.length) v.append(section(t('home.latest', { name: l.lib.Name }), row(l.items, 'poster'), '#/library/' + l.lib.Id)); });
        if (favs.length) v.append(section(t('home.favorites'), row(favs, 'poster'), '#/favorites'));
        if (!resume.length && !next.length && !latest.some(function (l) { return l.items.length; })) {
          v.append(el('div', { class: 'empty' }, el('h3', null, t('home.empty.t')), el('p', null, t('home.empty.d')),
            mayAsk() ? el('div', { class: 'btn-row', style: 'justify-content:center;margin-top:18px' },
              el('a', { class: 'btn btn-primary', href: '#/discover' }, t('nav.discover'))) : null));
        }
      });
    });
  }

  function hero(it, resumable) {
    var src = backdropImg(it, 1400) || wideImg(it, 1400);
    var isEp = it.Type === 'Episode';
    var meta = el('div', { class: 'meta' });
    if (isEp) meta.append(el('span', null, epCode(it) + ' · ' + (it.Name || '')));
    else if (it.ProductionYear) meta.append(el('span', null, String(it.ProductionYear)));
    if (it.CommunityRating) meta.append(el('span', { class: 'star' }, '★ ' + it.CommunityRating.toFixed(1)));
    if (it.RunTimeTicks) meta.append(el('span', null, fmtRuntime(it.RunTimeTicks)));
    var playing = resumable && it.UserData && it.UserData.PlaybackPositionTicks > 0;
    return el('div', { class: 'hero' }, src ? lazyImg(src, '') : null,
      el('div', { class: 'hero-in' },
        el('div', { class: 'kicker' }, playing ? t('home.resume') : t('home.new')),
        el('h1', null, isEp ? it.SeriesName : it.Name), meta,
        it.Overview ? el('p', { class: 'ov' }, it.Overview) : null,
        el('div', { class: 'btn-row' },
          btn(playing ? t('act.resume') : t('act.play'), 'play', function () { play(it); }, 'btn-primary'),
          el('a', { class: 'btn btn-ghost', href: '#/item/' + it.Id }, t('act.info')))));
  }

  // ------------------------------------------------------------------ library

  var SORTS = {
    name: ['SortName', 'Ascending'], added: ['DateCreated,SortName', 'Descending'], released: ['PremiereDate,ProductionYear,SortName', 'Descending'],
    rating: ['CommunityRating,SortName', 'Descending'], random: ['Random', 'Ascending'],
  };

  function pagedGrid(v, alive, fetchPage, kind) {
    var grid = el('div', { class: 'grid' + (kind === 'wide' ? ' wide' : '') });
    var sentinel = el('div', { class: 'more' });
    v.append(grid, sentinel);
    var start = 0, total = Infinity, busy = false;
    function more() {
      if (busy || start >= total || !alive()) return;
      busy = true;
      sentinel.textContent = '';
      sentinel.append(el('div', { class: 'sk', style: 'width:120px;height:14px' }));
      fetchPage(start).then(function (res) {
        if (!alive()) return;
        busy = false;
        var items = res.Items || [];
        total = res.TotalRecordCount != null ? res.TotalRecordCount : start + items.length;
        if (!items.length) total = start;
        start += items.length;
        items.forEach(function (it) { grid.append(card(it, kind)); });
        sentinel.textContent = '';
        if (start === 0) grid.replaceWith(el('div', { class: 'empty' }, el('h3', null, '—')));
        else if (start < total) {
          sentinel.append(btn(t('act.more'), null, more));
          if (!('IntersectionObserver' in window)) return;
        }
      }).catch(function (e) {
        busy = false;
        sentinel.textContent = '';
        sentinel.append(errorBox(e, more));
      });
    }
    var io = 'IntersectionObserver' in window ? new IntersectionObserver(function (en) { if (en[0].isIntersecting) more(); }, { rootMargin: '800px' }) : null;
    if (io) io.observe(sentinel);
    more();
    return function () { if (io) io.disconnect(); };
  }

  function viewLibrary(v, m, alive) {
    var id = m[1];
    return api('/Items/' + id + '?' + q({ userId: uid() })).then(function (lib) {
      if (!alive()) return;
      var ct = lib.CollectionType;
      var types = ct === 'movies' ? 'Movie' : ct === 'tvshows' ? 'Series' : ct === 'boxsets' ? 'BoxSet' : ct === 'musicvideos' ? 'MusicVideo' : null;
      var store = 'aurel_sort_' + id;
      var st = { sort: 'name', filter: '', genre: '' };
      try { Object.assign(st, JSON.parse(localStorage.getItem(store) || '{}')); } catch (_) {}
      var head = el('div', null, el('h1', { class: 'page-title' }, lib.Name));
      var sortSel = el('select', { class: 'field', 'aria-label': t('sort.label'), style: 'max-width:200px;border-radius:999px' },
        Object.keys(SORTS).map(function (k) { return el('option', { value: k, selected: st.sort === k }, t('sort.' + k)); }));
      var filters = el('div', { class: 'chips' });
      [['', 'flt.all'], ['IsUnplayed', 'flt.unplayed'], ['IsFavorite', 'flt.fav']].forEach(function (f) {
        filters.append(el('button', { type: 'button', class: 'chip' + (st.filter === f[0] ? ' on' : ''), onclick: function () { st.filter = f[0]; reload(); } }, t(f[1])));
      });
      var genres = el('div', { class: 'chips', style: 'margin-top:10px' });
      var body = el('div');
      v.append(head, el('div', { class: 'toolbar' }, sortSel, el('div', { class: 'grow' }, filters)), genres, el('div', { style: 'height:14px' }), body);
      sortSel.addEventListener('change', function () { st.sort = sortSel.value; reload(); });
      if (types) {
        api('/Genres?' + q({ userId: uid(), parentId: id, sortBy: 'SortName' })).then(function (g) {
          if (!alive()) return;
          var list = g.Items || [];
          if (!list.length) return;
          genres.append(el('button', { type: 'button', 'data-g': '', class: 'chip' + (!st.genre ? ' on' : ''), onclick: function () { st.genre = ''; reload(); } }, t('flt.all')));
          list.forEach(function (x) {
            genres.append(el('button', { type: 'button', 'data-g': x.Id, class: 'chip' + (st.genre === x.Id ? ' on' : ''), onclick: function () { st.genre = x.Id; reload(); } }, x.Name));
          });
        }).catch(function () {});
      }
      var stop = null;
      function reload() {
        try { localStorage.setItem(store, JSON.stringify(st)); } catch (_) {}
        Array.prototype.forEach.call(filters.children, function (c, i) { c.classList.toggle('on', ['', 'IsUnplayed', 'IsFavorite'][i] === st.filter); });
        Array.prototype.forEach.call(genres.children, function (c) { c.classList.toggle('on', c.getAttribute('data-g') === (st.genre || '')); });
        if (stop) stop();
        body.textContent = '';
        var s = SORTS[st.sort] || SORTS.name;
        stop = pagedGrid(body, alive, function (start) {
          return api('/Items?' + q({
            userId: uid(), parentId: id, recursive: types ? true : undefined, includeItemTypes: types || undefined,
            sortBy: s[0], sortOrder: s[1], filters: st.filter || undefined, genreIds: st.genre || undefined,
            startIndex: start, limit: 60, fields: 'PrimaryImageAspectRatio,ProductionYear,EndDate', enableTotalRecordCount: true,
            imageTypeLimit: 1, enableImageTypes: 'Primary',
          }));
        }, 'poster');
      }
      reload();
      cleanup = function () { if (stop) stop(); };
    });
  }

  // ------------------------------------------------------------------ item details

  function viewItem(v, m, alive) {
    var id = m[1];
    return api('/Items/' + id + '?' + q({ userId: uid(), fields: 'Overview,Genres,People,Studios,Taglines,MediaSources,MediaStreams,RemoteTrailers,ProviderIds,ChildCount,EndDate' })).then(function (it) {
      if (!alive()) return;
      if (it.Type === 'Season' && it.SeriesId) { location.replace('#/item/' + it.SeriesId + '?season=' + it.Id); return; }
      if (it.Type === 'CollectionFolder' || it.Type === 'UserView') { location.replace('#/library/' + it.Id); return; }
      renderItem(v, it, alive);
    });
  }

  function renderItem(v, it, alive) {
    var isEp = it.Type === 'Episode';
    var playable = it.MediaType === 'Video' || it.Type === 'Movie' || isEp || it.Type === 'Video' || it.Type === 'MusicVideo';
    var back = backdropImg(it, 1600);
    if (back) v.append(el('div', { class: 'd-back' }, lazyImg(back, '')));
    var poster = isEp ? wideImg(it, 640) : primaryImg(it, 600);
    var meta = el('div', { class: 'meta' });
    if (isEp && it.PremiereDate) meta.append(el('span', null, new Date(it.PremiereDate).toLocaleDateString(lang)));
    else if (it.ProductionYear) meta.append(el('span', null, String(it.ProductionYear) + (it.Type === 'Series' && it.EndDate ? '–' + new Date(it.EndDate).getFullYear() : '')));
    if (it.OfficialRating) meta.append(el('span', { class: 'tag' }, it.OfficialRating));
    if (it.CommunityRating) meta.append(el('span', { class: 'star' }, '★ ' + it.CommunityRating.toFixed(1)));
    if (it.RunTimeTicks) meta.append(el('span', null, fmtRuntime(it.RunTimeTicks)));
    if (playable && it.RunTimeTicks) {
      var left = it.RunTimeTicks - ((it.UserData && it.UserData.PlaybackPositionTicks) || 0);
      meta.append(el('span', null, t('lbl.ends', { t: fmtClock(new Date(Date.now() + left / 10000)) })));
    }
    var sub = null;
    if (isEp) sub = el('div', { class: 'sub' }, el('a', { href: '#/item/' + it.SeriesId }, it.SeriesName || ''), ' · ' + epCode(it));
    var title = el('div', { class: 'd-title' }, sub, el('h1', null, it.Name || ''), meta);
    if (it.Genres && it.Genres.length) title.append(el('div', { class: 'chips', style: 'margin-top:12px' }, it.Genres.slice(0, 5).map(function (g) { return el('span', { class: 'tag' }, g); })));

    var sel = { mediaSourceId: null, audio: null, sub: null };
    var actions = el('div', { class: 'd-actions btn-row' });
    title.append(actions);
    v.append(el('div', { class: 'd-head' + (back ? '' : ' np') }, el('div', { class: 'd-poster' + (isEp ? ' w' : '') }, poster ? lazyImg(poster, '') : null), title));

    var ud = it.UserData || {};
    var resumeTicks = ud.PlaybackPositionTicks || 0;
    if (playable) {
      actions.append(btn(resumeTicks > 0 ? t('act.resume') + ' · ' + fmtRuntime(resumeTicks) : t('act.play'), 'play', function () { play(it, sel); }, 'btn-primary'));
      if (resumeTicks > 0) actions.append(btn(t('act.restart'), 'restart', function () { play(it, Object.assign({ fromStart: true }, sel)); }));
    } else if (it.Type === 'Series' || it.Type === 'BoxSet' || it.Type === 'Season') {
      actions.append(btn(t('act.play'), 'play', function () { play(it); }, 'btn-primary'));
    }
    var trailer = (it.RemoteTrailers || [])[0];
    if (trailer && trailer.Url) actions.append(btn(t('act.trailer'), 'film', function () { openExternal(trailer.Url); }));
    var favBtn = iconBtn(ud.IsFavorite ? 'heartOn' : 'heart', t('act.fav'), function () {
      var on = !ud.IsFavorite;
      api('/UserFavoriteItems/' + it.Id + '?' + q({ userId: uid() }), { method: on ? 'POST' : 'DELETE' }).then(function (d) {
        ud.IsFavorite = d ? d.IsFavorite : on;
        favBtn.innerHTML = svg(ud.IsFavorite ? 'heartOn' : 'heart');
        favBtn.classList.toggle('on', ud.IsFavorite);
        toast(t(ud.IsFavorite ? 'toast.fav.on' : 'toast.fav.off'));
      }).catch(function (e) { toast(e.message); });
    }, 'btn-ghost' + (ud.IsFavorite ? ' on' : ''));
    favBtn.style.cssText = 'width:46px;height:46px;border-color:var(--line-2)';
    var playedBtn = iconBtn('check', t('act.played'), function () {
      var on = !ud.Played;
      api('/UserPlayedItems/' + it.Id + '?' + q({ userId: uid() }), { method: on ? 'POST' : 'DELETE' }).then(function (d) {
        ud.Played = d ? d.Played : on;
        playedBtn.classList.toggle('on', ud.Played);
        toast(t(ud.Played ? 'toast.played.on' : 'toast.played.off'));
        if (it.Type === 'Series') route(true);
      }).catch(function (e) { toast(e.message); });
    }, 'btn-ghost' + (ud.Played ? ' on' : ''));
    playedBtn.style.cssText = 'width:46px;height:46px;border-color:var(--line-2)';
    if (it.Type !== 'BoxSet') actions.append(playedBtn);
    actions.append(favBtn);

    if (playable && it.MediaSources && it.MediaSources.length) title.append(streamPickers(it, sel));
    if (it.Taglines && it.Taglines[0]) v.append(el('p', { class: 'd-tagline' }, it.Taglines[0]));
    if (it.Overview) v.append(el('p', { class: 'd-overview' }, it.Overview));
    var facts = el('div', { class: 'd-facts' });
    var people = it.People || [];
    var directors = people.filter(function (p) { return p.Type === 'Director'; }).map(function (p) { return p.Name; });
    var writers = people.filter(function (p) { return p.Type === 'Writer'; }).map(function (p) { return p.Name; });
    if (directors.length) facts.append(el('div', null, el('b', null, t('lbl.director')), directors.join(lang === 'ar' ? '، ' : ', ')));
    if (writers.length) facts.append(el('div', null, el('b', null, t('lbl.writers')), writers.slice(0, 4).join(lang === 'ar' ? '، ' : ', ')));
    if (it.Studios && it.Studios.length) facts.append(el('div', null, el('b', null, t('lbl.studios')), it.Studios.slice(0, 3).map(function (s) { return s.Name; }).join(lang === 'ar' ? '، ' : ', ')));
    if (facts.children.length) v.append(facts);

    if (it.Type === 'Series') seriesBlock(v, it, alive);
    if (it.Type === 'BoxSet') {
      api('/Items?' + q({ userId: uid(), parentId: it.Id, sortBy: 'PremiereDate,ProductionYear,SortName', fields: 'PrimaryImageAspectRatio,ProductionYear' })).then(function (r) {
        if (alive() && r.Items && r.Items.length) v.append(section(t('lbl.collection'), el('div', { class: 'grid' }, r.Items.map(function (x) { return card(x); }))));
      }).catch(function () {});
    }
    if (isEp && it.SeriesId && it.SeasonId) {
      api('/Shows/' + it.SeriesId + '/Episodes?' + q({ userId: uid(), seasonId: it.SeasonId, fields: 'Overview,PrimaryImageAspectRatio', enableImageTypes: 'Primary,Thumb', imageTypeLimit: 1 })).then(function (r) {
        var others = (r.Items || []).filter(function (x) { return x.Id !== it.Id; });
        if (alive() && others.length) v.append(section(t('lbl.inseason'), row(others, 'wide', { sub: null })));
      }).catch(function () {});
    }
    var cast = people.filter(function (p) { return p.Type === 'Actor' || p.Type === 'GuestStar'; }).slice(0, 30);
    if (cast.length) v.append(section(t('lbl.cast'), el('div', { class: 'row round' }, cast.map(function (p) {
      return card({ Id: p.Id, Name: p.Name, Type: 'Person', Role: p.Role, PrimaryImageTag: p.PrimaryImageTag }, 'round');
    }))));
    if (!isEp) {
      api('/Items/' + it.Id + '/Similar?' + q({ userId: uid(), limit: 16, fields: 'PrimaryImageAspectRatio,ProductionYear' })).then(function (r) {
        if (alive() && r.Items && r.Items.length) v.append(section(t('lbl.similar'), row(r.Items, 'poster')));
      }).catch(function () {});
    }
  }

  /** Version, audio and subtitle choices; the player starts with them. */
  function streamPickers(it, sel) {
    var wrap = el('div', { class: 'selects' });
    var sources = it.MediaSources;
    function fill() {
      wrap.textContent = '';
      var ms = sources.filter(function (s) { return s.Id === sel.mediaSourceId; })[0] || sources[0];
      sel.mediaSourceId = ms.Id;
      if (sources.length > 1) {
        var vs = el('select', { class: 'field' }, sources.map(function (s) { return el('option', { value: s.Id, selected: s.Id === ms.Id }, s.Name || s.Container || s.Id); }));
        vs.addEventListener('change', function () { sel.mediaSourceId = vs.value; sel.audio = null; sel.sub = null; fill(); });
        wrap.append(el('label', null, t('lbl.version'), vs));
      }
      var streams = ms.MediaStreams || [];
      var audios = streams.filter(function (s) { return s.Type === 'Audio'; });
      var subs = streams.filter(function (s) { return s.Type === 'Subtitle'; });
      if (sel.audio == null) sel.audio = ms.DefaultAudioStreamIndex != null ? ms.DefaultAudioStreamIndex : (audios[0] ? audios[0].Index : null);
      if (sel.sub == null) sel.sub = ms.DefaultSubtitleStreamIndex != null ? ms.DefaultSubtitleStreamIndex : -1;
      if (audios.length > 1) {
        var as = el('select', { class: 'field' }, audios.map(function (s) { return el('option', { value: s.Index, selected: s.Index === sel.audio }, s.DisplayTitle || s.Language || ('#' + s.Index)); }));
        as.addEventListener('change', function () { sel.audio = +as.value; });
        wrap.append(el('label', null, t('lbl.audio'), as));
      }
      if (subs.length) {
        var ss = el('select', { class: 'field' }, el('option', { value: -1, selected: sel.sub === -1 }, t('lbl.off')),
          subs.map(function (s) { return el('option', { value: s.Index, selected: s.Index === sel.sub }, s.DisplayTitle || s.Language || ('#' + s.Index)); }));
        ss.addEventListener('change', function () { sel.sub = +ss.value; });
        wrap.append(el('label', null, t('lbl.subs'), ss));
      }
    }
    fill();
    return wrap;
  }

  function seriesBlock(v, it, alive) {
    var box = el('div');
    v.append(box);
    var wanted = hashQuery().season;
    Promise.all([
      api('/Shows/' + it.Id + '/Seasons?' + q({ userId: uid(), fields: 'UserData' })),
      api('/Shows/NextUp?' + q({ userId: uid(), seriesId: it.Id, limit: 1, enableResumable: true, fields: FIELDS, enableImageTypes: 'Primary,Thumb', imageTypeLimit: 1 })).catch(function () { return { Items: [] }; }),
    ]).then(function (r) {
      if (!alive()) return;
      var seasons = r[0].Items || [];
      var next = (r[1].Items || [])[0];
      if (next) box.append(section(t('home.next'), row([next], 'wide')));
      if (!seasons.length) return;
      var cur = seasons.filter(function (s) { return s.Id === wanted; })[0]
        || (next && seasons.filter(function (s) { return s.Id === next.SeasonId; })[0])
        || seasons.filter(function (s) { return s.IndexNumber > 0 && !(s.UserData && s.UserData.Played); })[0] || seasons[0];
      var chips = el('div', { class: 'chips' });
      var list = el('div', { class: 'eps', style: 'margin-top:14px' });
      var playAll = btn(t('act.playall'), 'play', function () { play(cur); }, 'btn-ghost btn-sm');
      box.append(el('section', { class: 'section' },
        el('div', { class: 'section-head' }, el('h2', null, t('lbl.episodes')), el('span', { style: 'margin-inline-start:auto' }, playAll)), chips, list));
      seasons.forEach(function (s) {
        var label = s.IndexNumber === 0 ? t('lbl.specials') : (s.IndexNumber != null ? t('lbl.season', { n: s.IndexNumber }) : s.Name);
        chips.append(el('button', { type: 'button', class: 'chip' + (s === cur ? ' on' : ''), onclick: function (e) {
          cur = s;
          Array.prototype.forEach.call(chips.children, function (c) { c.classList.remove('on'); });
          e.currentTarget.classList.add('on');
          history.replaceState(null, '', '#/item/' + it.Id + '?season=' + s.Id);
          stack[stack.length - 1] = location.hash;
          loadEps();
        } }, label));
      });
      function loadEps() {
        list.textContent = '';
        for (var i = 0; i < 4; i++) list.append(el('div', { class: 'sk', style: 'height:96px' }));
        var season = cur;
        api('/Shows/' + it.Id + '/Episodes?' + q({ userId: uid(), seasonId: season.Id, fields: 'Overview,PrimaryImageAspectRatio', enableImageTypes: 'Primary,Thumb', imageTypeLimit: 1 })).then(function (er) {
          if (!alive() || season !== cur) return;
          list.textContent = '';
          (er.Items || []).forEach(function (ep) { list.append(episodeRow(ep, er.Items)); });
        }).catch(function (e) { list.textContent = ''; list.append(errorBox(e, loadEps)); });
      }
      loadEps();
    }).catch(function () {});
  }

  function episodeRow(ep, all) {
    var ud = ep.UserData || {};
    var src = wideImg(ep, 440);
    var art = el('div', { class: 'art', role: 'button', tabindex: '0', 'aria-label': t('act.play') + ' ' + (ep.Name || ''), onclick: function () { play(ep, { queue: all }); } },
      src ? lazyImg(src, '') : null, el('div', { class: 'play-ov', html: svg('play') }));
    if (ud.PlayedPercentage > 0 && ud.PlayedPercentage < 100) art.append(el('div', { class: 'bar' }, el('i', { style: 'width:' + ud.PlayedPercentage.toFixed(1) + '%' })));
    var ov = el('p', null, ep.Overview || '');
    ov.addEventListener('click', function () { ov.classList.toggle('open'); });
    var playedBtn = iconBtn('check', t('act.played'), function () {
      var on = !ud.Played;
      api('/UserPlayedItems/' + ep.Id + '?' + q({ userId: uid() }), { method: on ? 'POST' : 'DELETE' }).then(function (d) {
        ud.Played = d ? d.Played : on;
        playedBtn.classList.toggle('on', ud.Played);
      }).catch(function (e) { toast(e.message); });
    }, ud.Played ? 'on' : '');
    return el('div', { class: 'ep' }, art,
      el('div', { class: 'info' },
        el('h3', null, (ep.IndexNumber != null ? ep.IndexNumber + '. ' : '') + (ep.Name || '')),
        el('div', { class: 'meta small' }, ep.RunTimeTicks ? el('span', null, fmtRuntime(ep.RunTimeTicks)) : null,
          ep.PremiereDate ? el('span', null, new Date(ep.PremiereDate).toLocaleDateString(lang)) : null),
        ov,
        el('div', { class: 'tools' }, playedBtn, el('a', { class: 'icon-btn', href: '#/item/' + ep.Id, 'aria-label': t('act.info'), html: svg('plus') }))));
  }

  function viewPerson(v, m, alive) {
    return Promise.all([
      api('/Items/' + m[1] + '?' + q({ userId: uid() })),
      api('/Items?' + q({ userId: uid(), personIds: m[1], recursive: true, includeItemTypes: 'Movie,Series', sortBy: 'PremiereDate,ProductionYear,SortName', sortOrder: 'Descending', fields: 'PrimaryImageAspectRatio,ProductionYear' })),
    ]).then(function (r) {
      if (!alive()) return;
      var p = r[0];
      var img = primaryImg(p, 500);
      var meta = el('div', { class: 'meta' });
      if (p.PremiereDate) meta.append(el('span', null, t('lbl.born', { d: new Date(p.PremiereDate).toLocaleDateString(lang) })));
      v.append(el('div', { class: 'd-head np' }, el('div', { class: 'd-poster' }, img ? lazyImg(img, '') : null),
        el('div', { class: 'd-title' }, el('h1', null, p.Name), meta)));
      if (p.Overview) v.append(el('p', { class: 'd-overview' }, p.Overview));
      var items = r[1].Items || [];
      if (items.length) v.append(section(t('lbl.filmography'), el('div', { class: 'grid' }, items.map(function (x) { return card(x); }))));
    });
  }

  function viewFavorites(v, m, alive) {
    v.append(el('h1', { class: 'page-title' }, t('home.favorites')));
    var stop = pagedGrid(v, alive, function (start) {
      return api('/Items?' + q({ userId: uid(), filters: 'IsFavorite', recursive: true, includeItemTypes: 'Movie,Series,Episode,BoxSet', sortBy: 'SortName', startIndex: start, limit: 60, fields: 'PrimaryImageAspectRatio,ProductionYear', enableTotalRecordCount: true }));
    }, 'poster');
    cleanup = stop;
  }

  // ------------------------------------------------------------------ search

  function viewSearch(v, m, alive) {
    var input = el('input', { class: 'field', type: 'search', placeholder: t('search.ph'), 'aria-label': t('search.ph'), autocomplete: 'off', enterkeyhint: 'search' });
    var out = el('div');
    v.append(el('h1', { class: 'page-title' }, t('nav.search')), el('div', { class: 'search-box' }, el('span', { html: svg('search') }), input), out);
    input.value = hashQuery().q || '';
    var timer = 0, seq = 0;
    function run() {
      var term = input.value.trim();
      history.replaceState(null, '', '#/search' + (term ? '?q=' + encodeURIComponent(term) : ''));
      stack[stack.length - 1] = location.hash;
      out.textContent = '';
      if (term.length < 2) { out.append(el('p', { class: 'muted', style: 'margin-top:18px' }, t('search.hint'))); return; }
      var my = ++seq;
      out.append(skeletonRows(2));
      Promise.all([
        api('/Items?' + q({ userId: uid(), searchTerm: term, recursive: true, includeItemTypes: 'Movie,Series,Episode,BoxSet', limit: 60, fields: 'PrimaryImageAspectRatio,ProductionYear', imageTypeLimit: 1 })).catch(function () { return { Items: [] }; }),
        api('/Persons?' + q({ userId: uid(), searchTerm: term, limit: 20 })).catch(function () { return { Items: [] }; }),
        !mayAsk() ? [{ items: [] }, { items: [] }] : Promise.all([
          api('/aurel/api/discover?' + q({ type: 'movie', search: term })).catch(function () { return { items: [] }; }),
          api('/aurel/api/discover?' + q({ type: 'series', search: term })).catch(function () { return { items: [] }; }),
        ]),
      ]).then(function (r) {
        if (!alive() || my !== seq) return;
        out.textContent = '';
        var items = r[0].Items || [];
        var groups = {};
        items.forEach(function (it) { (groups[it.Type] = groups[it.Type] || []).push(it); });
        ['Movie', 'Series', 'Episode', 'BoxSet'].forEach(function (k) {
          if (groups[k]) out.append(section(t('type.' + k), el('div', { class: 'grid' + (k === 'Episode' ? ' wide' : '') }, groups[k].map(function (x) { return card(x, k === 'Episode' ? 'wide' : 'poster'); }))));
        });
        var people = (r[1].Items || []);
        if (people.length) out.append(section(t('type.Person'), el('div', { class: 'row round' }, people.map(function (p) { return card(p, 'round'); }))));
        var req = r[2][0].items.concat(r[2][1].items).filter(function (x) { return x.state !== 'available'; }).slice(0, 24);
        if (req.length) out.append(section(t('search.req'), el('div', { class: 'grid' }, req.map(discoverCard))));
        if (!items.length && !people.length && !req.length) out.append(el('div', { class: 'empty' }, el('h3', null, t('search.none', { q: term }))));
      });
    }
    input.addEventListener('input', function () { clearTimeout(timer); timer = setTimeout(run, 380); });
    input.addEventListener('keydown', function (e) { if (e.key === 'Enter') { clearTimeout(timer); run(); input.blur(); } });
    run();
    if (!input.value) setTimeout(function () { input.focus(); }, 50);
    cleanup = function () { clearTimeout(timer); };
  }

  // ------------------------------------------------------------------ requests (Radarr / Sonarr)

  function discoverCard(x) {
    var art = el('div', { class: 'art' });
    var ph = el('div', { class: 'ph' }, x.name);
    if (x.poster) art.append(lazyImg(x.poster, '', function () { art.prepend(ph); })); else art.append(ph);
    if (x.state === 'available') art.append(el('div', { class: 'badge ok', 'aria-label': t('act.inlib'), html: svg('check') }));
    else if (x.state === 'wanted') art.append(el('div', { class: 'badge want', 'aria-label': t('act.requested'), html: svg('clock') }));
    var a = el('a', { class: 'card', href: '#' }, art, el('div', { class: 't' }, x.name), el('div', { class: 's' }, x.year || ''));
    a.addEventListener('click', function (e) { e.preventDefault(); requestSheet(x, a); });
    return a;
  }

  function requestSheet(x, cardNode) {
    var state = x.state;
    var action = el('div', { class: 'btn-row', style: 'margin-top:18px' });
    function paint() {
      action.textContent = '';
      if (state === 'available') action.append(el('span', { class: 'tag', style: 'color:var(--ok);border-color:rgba(52,211,153,.4)' }, t('act.inlib')));
      else if (state === 'wanted') action.append(el('span', { class: 'tag', style: 'color:var(--warn);border-color:rgba(245,184,65,.4)' }, t('act.requested')),
        el('a', { class: 'btn btn-ghost btn-sm', href: '#/downloads' }, t('nav.downloads')));
      else action.append(reqBtn);
      action.append(btn(t('act.close'), null, function () { close(); }, 'btn-ghost'));
    }
    var reqBtn = btn(t('act.request'), 'plus', function () {
      reqBtn.disabled = true;
      api('/aurel/api/request', { method: 'POST', body: { imdb: x.imdb, type: x.type, name: x.name, year: x.year } }).then(function () {
        state = x.state = 'wanted';
        toast(t('disc.sent'));
        paint();
        if (cardNode) {
          var art = cardNode.querySelector('.art');
          if (art && !art.querySelector('.badge')) art.append(el('div', { class: 'badge want', html: svg('clock') }));
        }
      }).catch(function (e) {
        reqBtn.disabled = false;
        toast(t('disc.failed', { e: e.message }));
      });
    }, 'btn-primary');
    var meta = el('div', { class: 'meta', style: 'margin-top:6px' }, x.year ? el('span', null, x.year) : null,
      x.rating ? el('span', { class: 'star' }, '★ ' + x.rating) : null, el('span', { class: 'tag' }, x.type === 'series' ? t('disc.series') : t('disc.movies')));
    var sheet = el('div', { class: 'sheet', role: 'dialog', 'aria-modal': 'true', 'aria-label': x.name },
      el('div', { class: 's-head' }, x.poster ? lazyImg(x.poster, '') : el('div', { class: 'sk', style: 'aspect-ratio:2/3' }),
        el('div', null, el('h2', null, x.name), meta,
          x.genres && x.genres.length ? el('div', { class: 'chips', style: 'margin-top:10px;flex-wrap:wrap' }, x.genres.slice(0, 4).map(function (g) { return el('span', { class: 'tag' }, g); })) : null)),
      x.description ? el('p', null, x.description) : null, action, el('p', { class: 'small dim' }, t('disc.note')));
    var bg = el('div', { class: 'sheet-bg' }, sheet);
    bg.addEventListener('click', function (e) { if (e.target === bg) close(); });
    var close = overlay(bg);
    paint();
  }

  function viewDiscover(v, m, alive) {
    var st = { type: 'movie', list: 'top' };
    try { Object.assign(st, JSON.parse(sessionStorage.getItem('aurel_disc') || '{}')); } catch (_) {}
    var types = el('div', { class: 'chips' });
    var lists = el('div', { class: 'chips', style: 'margin-top:10px' });
    var input = el('input', { class: 'field', type: 'search', placeholder: t('disc.ph'), 'aria-label': t('disc.ph'), enterkeyhint: 'search' });
    var out = el('div', { style: 'margin-top:18px' });
    v.append(el('h1', { class: 'page-title' }, t('disc.title')), el('div', { class: 'search-box', style: 'margin-bottom:14px' }, el('span', { html: svg('search') }), input), types, lists, out);
    var seq = 0, timer = 0, count = 0;
    function chips() {
      types.textContent = '';
      [['movie', 'disc.movies'], ['series', 'disc.series']].forEach(function (c) {
        types.append(el('button', { type: 'button', class: 'chip' + (st.type === c[0] ? ' on' : ''), onclick: function () { st.type = c[0]; if (st.type === 'series' && st.list === 'latest') st.list = 'top'; load(); } }, t(c[1])));
      });
      lists.textContent = '';
      var ls = [['top', 'disc.popular'], ['imdbRating', 'disc.top']];
      if (st.type === 'movie') ls.push(['latest', 'disc.new']);
      ls.forEach(function (c) {
        lists.append(el('button', { type: 'button', class: 'chip' + (st.list === c[0] && !input.value.trim() ? ' on' : ''), onclick: function () { st.list = c[0]; input.value = ''; load(); } }, t(c[1])));
      });
    }
    function load(more) {
      try { sessionStorage.setItem('aurel_disc', JSON.stringify(st)); } catch (_) {}
      chips();
      var term = input.value.trim();
      var my = ++seq;
      if (!more) {
        count = 0;
        out.textContent = '';
        var g = el('div', { class: 'grid' });
        for (var i = 0; i < 12; i++) g.append(el('div', { class: 'sk', style: 'aspect-ratio:2/3' }));
        out.append(g);
      }
      api('/aurel/api/discover?' + q({ type: st.type, list: term ? undefined : st.list, search: term || undefined, skip: more ? count : undefined })).then(function (r) {
        if (!alive() || my !== seq) return;
        var items = r.items || [];
        var grid = out.querySelector('.grid.real');
        if (!more) { out.textContent = ''; grid = el('div', { class: 'grid real' }); out.append(grid); }
        var old = out.querySelector('.more');
        if (old) old.remove();
        items.forEach(function (x) { grid.append(discoverCard(x)); });
        count += items.length;
        if (!count) out.append(el('div', { class: 'empty' }, el('h3', null, term ? t('search.none', { q: term }) : '—')));
        else if (!term && st.list !== 'latest' && items.length >= 20) out.append(el('div', { class: 'more' }, btn(t('act.more'), null, function () { load(true); })));
      }).catch(function (e) {
        if (!alive() || my !== seq) return;
        out.textContent = '';
        out.append(el('div', { class: 'err' }, t('disc.offline')), errorBox(e, function () { load(); }));
      });
    }
    input.addEventListener('input', function () { clearTimeout(timer); timer = setTimeout(function () { load(); }, 450); });
    load();
    cleanup = function () { clearTimeout(timer); };
  }

  // ------------------------------------------------------------------ downloads

  function viewDownloads(v, m, alive) {
    v.append(el('h1', { class: 'page-title' }, t('dl.title')));
    var list = el('div', { class: 'list' });
    v.append(list);
    for (var i = 0; i < 3; i++) list.append(el('div', { class: 'sk', style: 'height:100px;border-radius:16px' }));
    var timer = 0;
    function stateText(x) {
      if (x.warning) return t('dl.warn');
      if (x.state === 'importPending' || x.state === 'importing' || x.status === 'completed') return t('dl.importing');
      if (x.status === 'paused') return t('dl.paused');
      if (x.status === 'delay') return t('dl.better');
      if (x.status === 'queued') return t('dl.queued');
      return t('dl.downloading');
    }
    function fmtLeft(s) {
      if (!s) return '';
      var mm = s.match(/^(?:(\d+)\.)?(\d+):(\d+):(\d+)/);
      if (!mm) return s;
      var d = +(mm[1] || 0), h = +mm[2] + d * 24, mi = +mm[3];
      if (h) return t('hmin', { h: h, m: mi });
      return t('min', { n: Math.max(1, mi) });
    }
    function load() {
      api('/aurel/api/downloads').then(function (r) {
        if (!alive()) return;
        list.textContent = '';
        var items = r.items || [];
        if ((r.unavailable || []).length === 2) list.append(el('div', { class: 'note' }, t('dl.off')));
        if (!items.length && (r.unavailable || []).length < 2) list.append(el('div', { class: 'empty' }, el('h3', null, t('dl.empty.t')), el('p', null, t('dl.empty.d'))));
        items.sort(function (a, b) { return b.progress - a.progress; }).forEach(function (x) {
          var left = fmtLeft(x.timeleft);
          list.append(el('div', { class: 'dl' + (x.warning ? ' warn' : '') },
            x.poster ? el('img', { src: x.poster, alt: '', loading: 'lazy' }) : el('div', { class: 'noimg' }),
            el('div', { style: 'min-width:0' },
              el('h3', null, x.title), x.sub ? el('div', { class: 'small muted', style: 'white-space:nowrap;overflow:hidden;text-overflow:ellipsis' }, x.sub) : null,
              el('div', { class: 'prog', role: 'progressbar', 'aria-valuenow': Math.round(x.progress), 'aria-valuemin': 0, 'aria-valuemax': 100 }, el('i', { style: 'width:' + x.progress + '%' })),
              el('div', { class: 'line' }, el('span', null, stateText(x) + ' · ' + Math.round(x.progress) + '%'),
                el('span', null, x.size ? t('dl.of', { a: fmtSize(x.size - x.left), b: fmtSize(x.size) }) + (left && x.status === 'downloading' ? ' · ' + t('dl.left', { t: left }) : '') : '')))));
        });
        timer = setTimeout(load, 5000);
      }).catch(function (e) {
        if (!alive()) return;
        list.textContent = '';
        list.append(errorBox(e, load));
      });
    }
    load();
    cleanup = function () { clearTimeout(timer); };
  }

  // ------------------------------------------------------------------ me

  function viewMe(v) {
    v.append(el('h1', { class: 'page-title' }, t('me.title')));
    var me = el('div', { class: 'me' });
    v.append(me);
    me.append(el('div', { class: 'me-card' }, el('div', { class: 'me-user' }, avatar(160),
      el('div', null, el('h2', null, S.user.Name), el('div', { class: 'small muted' }, (S.server.ServerName || '') + ' · Jellyfin ' + (S.server.Version || ''))))));
    var player = el('div', { class: 'me-card' }, el('h2', null, t('me.player')));
    if (inApp()) {
      player.append(el('p', { class: 'small muted' }, nativePlayerOn() ? t('me.native.on') : t('me.native.off')));
      if (window.NativeShell && window.NativeShell.openClientSettings) player.append(el('div', { class: 'btn-row' }, btn(t('me.appsettings'), 'settings', function () { window.NativeShell.openClientSettings(); })));
    } else {
      player.append(el('p', { class: 'small muted' }, t('me.web')));
    }
    me.append(player);
    me.append(playerSettings());
    var langSel = el('select', { class: 'field', 'aria-label': t('me.lang'), style: 'border-radius:12px' },
      el('option', { value: 'ar', selected: lang === 'ar' }, 'العربية'), el('option', { value: 'en', selected: lang === 'en' }, 'English'));
    langSel.addEventListener('change', function () {
      lang = langSel.value;
      try { localStorage.setItem('aurel_lang', lang); } catch (_) {}
      applyLang();
      shell();
      route(true);
    });
    me.append(el('div', { class: 'me-card' }, el('h2', null, t('me.lang')), langSel));
    var links = el('div', { class: 'btn-row' }, el('a', { class: 'btn btn-ghost', href: '#/favorites' }, t('me.favs')));
    if (inApp() && window.NativeShell && window.NativeShell.selectServer) links.append(btn(t('me.change'), 'server', function () { window.NativeShell.selectServer(); }));
    me.append(el('div', { class: 'me-card' }, links, el('p', { class: 'small dim' }, t('me.about', { v: (S.info && S.info.version) || '' }))));
  }

  function playerSettings() {
    var card = el('div', { class: 'me-card' }, el('h2', null, t('ps.title')));
    function row(label, control) { card.append(el('label', { class: 'set-row' }, el('span', null, label), control)); }
    function select(opts, value, onChange) {
      var sel = el('select', { class: 'field', style: 'border-radius:12px' }, opts.map(function (o) { return el('option', { value: String(o[0]), selected: String(o[0]) === String(value) }, o[1]); }));
      sel.addEventListener('change', function () { onChange(sel.value); savePS(); });
      return sel;
    }
    function check(value, onChange) {
      var c = el('input', { type: 'checkbox', class: 'switch', checked: value });
      c.addEventListener('change', function () { onChange(c.checked); savePS(); });
      return c;
    }
    if (inApp()) row(t('ps.engine'), select([['auto', t('ps.engine.auto')], ['page', t('ps.engine.page')]], PS.engine, function (v) { PS.engine = v; }));
    row(t('ps.quality'), select(QUALITIES.map(function (b) { return [b, qualityLabel(b)]; }), PS.quality, function (v) { PS.quality = +v; }));
    row(t('ps.skip'), select([['button', t('ps.skip.button')], ['auto', t('ps.skip.auto')], ['off', t('ps.skip.off')]], PS.skip, function (v) { PS.skip = v; }));
    row(t('ps.autonext'), check(PS.autonext, function (v) { PS.autonext = v; }));
    row(t('ps.gestures'), check(PS.gestures, function (v) { PS.gestures = v; }));
    row(t('ps.held'), select([[1.5, '1.5×'], [2, '2×'], [3, '3×'], [4, '4×']], PS.held, function (v) { PS.held = +v; }));
    row(t('ps.sub') + ' · ' + t('pl.subsize'), select([[70, '70%'], [100, '100%'], [130, '130%'], [170, '170%']], PS.subSize, function (v) { PS.subSize = +v; }));
    row(t('pl.subcolor'), select([['#ffffff', t('pl.c.white')], ['#ffe14d', t('pl.c.yellow')], ['#7be0ff', t('pl.c.cyan')]], PS.subColor, function (v) { PS.subColor = v; }));
    row(t('pl.subbg'), select([['shadow', t('pl.bg.shadow')], ['box', t('pl.bg.box')], ['none', t('pl.bg.none')]], PS.subBg, function (v) { PS.subBg = v; }));
    card.append(el('p', { class: 'small dim' }, t('ps.note')));
    return card;
  }

  // ------------------------------------------------------------------ playback

  function openExternal(url) {
    if (window.NativeShell && window.NativeShell.openUrl) window.NativeShell.openUrl(url, '_blank');
    else window.open(url, '_blank', 'noopener');
  }

  /** Resolves what to play: a series or season becomes its next episode, a collection its first title. */
  function resolvePlayable(it) {
    if (it.Type === 'Series') {
      return api('/Shows/NextUp?' + q({ userId: uid(), seriesId: it.Id, limit: 1, enableResumable: true })).then(function (r) {
        var n = (r.Items || [])[0];
        if (n) return n;
        return api('/Shows/' + it.Id + '/Episodes?' + q({ userId: uid(), limit: 1 })).then(function (e) { return (e.Items || [])[0]; });
      });
    }
    if (it.Type === 'Season') {
      return api('/Shows/' + it.SeriesId + '/Episodes?' + q({ userId: uid(), seasonId: it.Id })).then(function (e) {
        var eps = e.Items || [];
        return eps.filter(function (x) { return !(x.UserData && x.UserData.Played); })[0] || eps[0];
      });
    }
    if (it.Type === 'BoxSet') {
      return api('/Items?' + q({ userId: uid(), parentId: it.Id, sortBy: 'PremiereDate,ProductionYear,SortName', limit: 1 })).then(function (r) { return (r.Items || [])[0]; });
    }
    return Promise.resolve(it);
  }

  function play(it, opts) {
    opts = opts || {};
    resolvePlayable(it).then(function (target) {
      if (!target) return;
      var queueP = opts.queue ? Promise.resolve(opts.queue) : (target.Type === 'Episode' && target.SeriesId && target.SeasonId
        ? api('/Shows/' + target.SeriesId + '/Episodes?' + q({ userId: uid(), seasonId: target.SeasonId })).then(function (r) { return r.Items || []; }).catch(function () { return [target]; })
        : Promise.resolve([target]));
      return queueP.then(function (queue) {
        var idx = queue.map(function (x) { return x.Id; }).indexOf(target.Id);
        var rest = idx >= 0 ? queue.slice(idx) : [target];
        var start = opts.fromStart ? 0 : ((target.UserData && target.UserData.PlaybackPositionTicks) || 0);
        var own = it.Id === target.Id;
        if (PS.engine !== 'page' && nativePlayerOn()) {
          toast(t('toast.native'));
          window.NativePlayer.loadPlayer(JSON.stringify({
            ids: rest.map(function (x) { return x.Id; }), startIndex: 0, startPositionTicks: start,
            mediaSourceId: own ? opts.mediaSourceId || undefined : undefined,
            audioStreamIndex: own && opts.audio != null ? opts.audio : undefined,
            subtitleStreamIndex: own && opts.sub != null ? opts.sub : undefined,
          }), JSON.stringify({ maxStreamingBitrateLocal: PS.quality || 140000000, maxStreamingBitrateRemote: PS.quality || 140000000 }));
          return;
        }
        WebPlayer.open(rest, start, own ? opts : {});
      });
    }).catch(function (e) { toast(e.message); });
  }

  // ------------------------------------------------------------------ player settings (kept on this device)

  var PS_DEFAULT = { engine: 'auto', quality: 0, gestures: true, autonext: true, skip: 'button', held: 2, subSize: 100, subColor: '#ffffff', subBg: 'shadow' };
  var PS = (function () {
    var saved = {};
    try { saved = JSON.parse(localStorage.getItem('aurel_player') || '{}') || {}; } catch (_) {}
    var o = {};
    Object.keys(PS_DEFAULT).forEach(function (k) { o[k] = saved[k] !== undefined && typeof saved[k] === typeof PS_DEFAULT[k] ? saved[k] : PS_DEFAULT[k]; });
    return o;
  })();
  function savePS() { try { localStorage.setItem('aurel_player', JSON.stringify(PS)); } catch (_) {} }
  var QUALITIES = [0, 20000000, 8000000, 4000000, 2000000, 1000000];
  function qualityLabel(b) {
    return b ? ({ 20000000: '1080p · 20 Mbps', 8000000: '1080p · 8 Mbps', 4000000: '720p · 4 Mbps', 2000000: '480p · 2 Mbps', 1000000: '360p · 1 Mbps' })[b] || (b / 1e6 + ' Mbps') : t('pl.auto');
  }

  /**
   * The page's own player. It asks the browser what it can really decode (MediaCapabilities), lets Jellyfin transcode
   * everything else to H.264 / AAC, and switches to a transcode by itself when a direct play gives sound but no picture.
   * Inside the Jellyfin app the app's own player is used instead (see play()); this one is the fallback.
   */
  var WebPlayer = (function () {
    var probe = document.createElement('video');
    var can = function (type) { try { return !!probe.canPlayType(type).replace('no', ''); } catch (_) { return false; } };
    var hlsNative = can('application/vnd.apple.mpegurl') || can('application/x-mpegURL');
    var hasMse = !!(window.MediaSource || window.ManagedMediaSource);
    var capsP = null, hlsJsP = null;
    var forceTranscode = {};

    function decodes(contentType, w, h, bitrate) {
      var mc = navigator.mediaCapabilities;
      if (!mc || !mc.decodingInfo) return Promise.resolve(false);
      return mc.decodingInfo({ type: 'file', video: { contentType: contentType, width: w, height: h, bitrate: bitrate, framerate: 30 } })
        .then(function (r) { return !!(r.supported && r.smooth && r.powerEfficient); }, function () { return false; });
    }
    /** Which codecs this screen decodes smoothly and efficiently (a software decoder would stutter). */
    function capabilities() {
      if (!capsP) {
        capsP = Promise.all([
          decodes('video/mp4; codecs="hvc1.1.6.L120.90"', 1920, 1080, 8e6),
          decodes('video/mp4; codecs="hvc1.2.4.L120.90"', 1920, 1080, 8e6),
          decodes('video/mp4; codecs="av01.0.08M.08"', 1920, 1080, 6e6),
          decodes('video/mp4; codecs="vp09.00.10.08"', 1920, 1080, 6e6),
        ]).then(function (r) { return { hevc: r[0], hevc10: r[1], av1: r[2], vp9: r[3] }; });
      }
      return capsP;
    }
    function loadHlsJs() {
      if (!hlsJsP) {
        hlsJsP = new Promise(function (resolve) {
          if (window.Hls) { resolve(window.Hls.isSupported() ? window.Hls : null); return; }
          var s = el('script', { src: 'hls.min.js' });
          s.onload = function () { resolve(window.Hls && window.Hls.isSupported() ? window.Hls : null); };
          s.onerror = function () { resolve(null); };
          document.head.append(s);
        });
      }
      return hlsJsP;
    }

    function profile(caps, maxBitrate, hlsOk) {
      var vc = ['h264'];
      if (caps.hevc) vc.push('hevc');
      if (caps.av1) vc.push('av1');
      if (caps.vp9) vc.push('vp9');
      var ac = ['aac', 'mp3'];
      if (can('audio/mp4; codecs="opus"') || can('audio/webm; codecs="opus"')) ac.push('opus');
      if (can('audio/mp4; codecs="flac"')) ac.push('flac');
      if (can('audio/mp4; codecs="ac-3"')) ac.push('ac3');
      if (can('audio/mp4; codecs="ec-3"')) ac.push('eac3');
      var direct = [{ Container: 'mp4,m4v,mov', Type: 'Video', VideoCodec: vc.join(','), AudioCodec: ac.join(',') }];
      if (caps.vp9 || caps.av1) direct.push({ Container: 'webm', Type: 'Video', VideoCodec: 'vp8,vp9,av1', AudioCodec: 'vorbis,opus' });
      if (can('video/x-matroska')) direct.push({ Container: 'mkv', Type: 'Video', VideoCodec: vc.join(','), AudioCodec: ac.join(',') });
      return {
        MaxStreamingBitrate: maxBitrate, MaxStaticBitrate: maxBitrate,
        DirectPlayProfiles: direct,
        TranscodingProfiles: [hlsOk
          ? { Container: 'ts', Type: 'Video', AudioCodec: 'aac,mp3', VideoCodec: 'h264', Context: 'Streaming', Protocol: 'hls', MaxAudioChannels: '2', MinSegments: 1, BreakOnNonKeyFrames: true }
          : { Container: 'mp4', Type: 'Video', AudioCodec: 'aac', VideoCodec: 'h264', Context: 'Streaming', Protocol: 'http', MaxAudioChannels: '2' }],
        ContainerProfiles: [],
        CodecProfiles: [
          // 10-bit H.264 and very high levels have no hardware decoder on most phones
          { Type: 'Video', Codec: 'h264', Conditions: [
            { Condition: 'LessThanEqual', Property: 'VideoBitDepth', Value: '8', IsRequired: false },
            { Condition: 'LessThanEqual', Property: 'VideoLevel', Value: '51', IsRequired: false }] },
          { Type: 'Video', Codec: 'hevc', Conditions: [
            { Condition: 'LessThanEqual', Property: 'VideoBitDepth', Value: caps.hevc10 ? '10' : '8', IsRequired: false }] },
        ],
        SubtitleProfiles: [{ Format: 'vtt', Method: 'External' }, { Format: 'ass', Method: 'Encode' }, { Format: 'ssa', Method: 'Encode' },
          { Format: 'pgssub', Method: 'Encode' }, { Format: 'dvdsub', Method: 'Encode' }, { Format: 'dvbsub', Method: 'Encode' }],
      };
    }

    function noToken(url) {
      return url.replace(/([?&])(api_key|ApiKey)=[^&]*&?/gi, '$1').replace(/[?&]$/, '');
    }
    function clock(s) {
      s = Math.max(0, Math.floor(s || 0));
      var h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, x = s % 60;
      return (h ? h + ':' + (m < 10 ? '0' : '') : '') + m + ':' + (x < 10 ? '0' : '') + x;
    }
    function cueStyle() {
      var st = document.getElementById('aurel-cue');
      if (!st) { st = el('style', { id: 'aurel-cue' }); document.head.append(st); }
      st.textContent = '.player video::cue{font-size:' + PS.subSize + '%;color:' + PS.subColor + ';background-color:' + (PS.subBg === 'box' ? 'rgba(0,0,0,.75)' : 'transparent') +
        ';text-shadow:' + (PS.subBg === 'shadow' ? '0 0 4px #000,0 0 2px #000,1px 1px 2px #000' : 'none') + '}';
    }

    function open(queue, startTicks, choice) {
      cueStyle();
      var idx = 0;
      var item = queue[0];
      var qual = PS.quality, speed = 1, fit = 'contain', locked = false, subDelay = 0, bright = 1, dragging = false;
      var segs = [], nextCancelled = false, nextTimer = 0, hls = null, checkTimer = 0;
      var video = el('video', { playsinline: true, autoplay: true, preload: 'auto' });
      video.setAttribute('webkit-playsinline', '');
      var titleB = el('b'), titleS = el('span');
      var msg = el('div', { class: 'p-msg' }, t('player.loading'));
      var surface = el('div', { class: 'p-surface' });
      var dim = el('div', { class: 'p-dim' });
      var hud = el('div', { class: 'p-hud hidden', 'aria-hidden': 'true' });
      var playBtn = el('button', { class: 'p-play', type: 'button', 'aria-label': 'Play / pause', html: svg('play') });
      var back10 = iconBtn('back10', '-10', function () { seekBy(-10); });
      var fwd10 = iconBtn('fwd10', '+10', function () { seekBy(10); });
      var curT = el('span', { class: 'tm' }, '0:00'), totT = el('span', { class: 'tm' }, '0:00');
      var barBuf = el('i', { class: 'buf' }), barPos = el('i', { class: 'pos' }), knob = el('i', { class: 'knob' });
      var bar = el('div', { class: 'p-bar', role: 'slider', tabindex: 0, 'aria-label': 'Seek' }, barBuf, barPos, knob);
      var tip = el('div', { class: 'p-tip hidden' });
      var skipBtn = el('button', { class: 'btn btn-primary p-skip hidden', type: 'button' });
      var nextCard = el('div', { class: 'p-nextcard hidden' });
      var speedBtn = el('button', { class: 'p-chipbtn', type: 'button', 'aria-label': t('pl.speed') }, '1×');
      var nextBtn = iconBtn('next', t('player.next'), function () { advance(); });
      var lockBtn = iconBtn('lock', t('pl.lock'), function () { setLock(true); });
      var unlockBtn = el('button', { class: 'p-unlock hidden', type: 'button', 'aria-label': t('pl.unlock'), html: svg('unlock') });
      var aspectBtn = iconBtn('aspect', t('pl.fit'), function () { cycleFit(); });
      var menuBtn = iconBtn('tracks', t('act.menu'), function () { toggleMenu(); });
      var pipBtn = document.pictureInPictureEnabled ? iconBtn('pip', t('pl.pip'), function () {
        if (document.pictureInPictureElement) document.exitPictureInPicture().catch(function () {});
        else video.requestPictureInPicture().catch(function () {});
      }) : null;
      var fsBtn = !inApp() ? iconBtn('expand', 'Fullscreen', function () { toggleFs(); }) : null;
      var root = el('div', { class: 'player', role: 'dialog', 'aria-label': 'Player' },
        video, surface, dim, msg, hud,
        el('div', { class: 'p-top' }, iconBtn('back', t('act.back'), function () { close(); }), el('div', { class: 't' }, titleB, titleS), menuBtn, pipBtn, fsBtn),
        el('div', { class: 'p-center' }, back10, playBtn, fwd10),
        el('div', { class: 'p-bottom' },
          el('div', { class: 'p-seekrow' }, curT, bar, totT),
          el('div', { class: 'p-actions' }, speedBtn, aspectBtn, lockBtn, nextBtn)),
        tip, skipBtn, nextCard, unlockBtn);
      var menu = null;
      var session = null; // { item, ms, playSessionId, method, audio, sub, offset, hls }
      var progressTimer = 0, idleTimer = 0;
      var close = overlay(root, function () {
        report('Stopped');
        clearInterval(progressTimer); clearTimeout(idleTimer); clearTimeout(nextTimer); clearTimeout(checkTimer);
        destroyHls();
        try { video.pause(); video.removeAttribute('src'); video.load(); } catch (_) {}
        if (window.NativeShell && window.NativeShell.disableFullscreen) window.NativeShell.disableFullscreen();
        if (document.fullscreenElement) document.exitFullscreen().catch(function () {});
        if (document.pictureInPictureElement) document.exitPictureInPicture().catch(function () {});
        try { if (screen.orientation && screen.orientation.unlock) screen.orientation.unlock(); } catch (_) {}
        if ('mediaSession' in navigator) { try { navigator.mediaSession.metadata = null; } catch (_) {} }
        route(true);
      });
      if (window.NativeShell && window.NativeShell.enableFullscreen) window.NativeShell.enableFullscreen();

      // ---- small helpers
      function destroyHls() { if (hls) { try { hls.destroy(); } catch (_) {} hls = null; } }
      function dur() { var rt = session && session.ms && session.ms.RunTimeTicks; return rt ? rt / TICKS : (isFinite(video.duration) ? video.duration : 0); }
      function cur() { return video.currentTime + ((session && session.offset) || 0); }
      function ticks() { return Math.round(cur() * TICKS); }
      function showHud(iconName, text) {
        hud.textContent = '';
        hud.insertAdjacentHTML('beforeend', svg(iconName));
        hud.append(el('span', null, text));
        hud.classList.remove('hidden');
        clearTimeout(showHud.t);
        showHud.t = setTimeout(function () { hud.classList.add('hidden'); }, 700);
      }
      function wake() {
        if (locked) return;
        root.classList.remove('idle');
        clearTimeout(idleTimer);
        idleTimer = setTimeout(function () { if (!video.paused && !menu && !dragging) root.classList.add('idle'); }, 3500);
      }
      function setLock(on) {
        locked = on;
        root.classList.toggle('locked', on);
        unlockBtn.classList.toggle('hidden', !on);
        if (on) { root.classList.add('idle'); if (menu) toggleMenu(); } else wake();
        if (on) showHud('lock', t('pl.lock'));
      }
      function toggleFs() {
        if (document.fullscreenElement) document.exitFullscreen().catch(function () {});
        else if (root.requestFullscreen) {
          root.requestFullscreen().then(function () {
            try { if (screen.orientation && screen.orientation.lock) screen.orientation.lock('landscape').catch(function () {}); } catch (_) {}
          }).catch(function () {});
        }
      }
      function cycleFit() {
        fit = fit === 'contain' ? 'cover' : fit === 'cover' ? 'fill' : 'contain';
        video.style.objectFit = fit;
        var name = fit === 'contain' ? 'pl.fit' : fit === 'cover' ? 'pl.fill' : 'pl.stretch';
        showHud('aspect', t(name));
        aspectBtn.setAttribute('aria-label', t(name)); aspectBtn.title = t(name);
      }
      function setSpeed(v) {
        speed = v;
        video.playbackRate = v;
        speedBtn.textContent = v + '×';
      }
      function setBright(v) {
        bright = Math.min(1, Math.max(0.15, v));
        dim.style.opacity = String(1 - bright);
        showHud('sun', Math.round(bright * 100) + '%');
      }
      function setVolume(v) {
        video.muted = false;
        video.volume = Math.min(1, Math.max(0, v));
        showHud('vol', Math.round(video.volume * 100) + '%');
      }
      function togglePlay() {
        if (video.paused) { var p = video.play(); if (p && p.catch) p.catch(function () {}); } else video.pause();
      }
      function seekTo(sec) {
        var d = dur();
        sec = Math.max(0, d ? Math.min(sec, d - 1) : sec);
        if (session && session.offset != null && session.method === 'Transcode' && !session.hls) {
          // a progressive transcode cannot jump: ask Jellyfin to start a new one at that point
          var s = session;
          report('Stopped');
          session = null;
          load(s.item, Math.round(sec * TICKS), { mediaSourceId: s.ms.Id, audio: s.audio, sub: s.sub, forceTranscode: true });
          return;
        }
        video.currentTime = sec;
        paint();
      }
      function seekBy(d) { seekTo(cur() + d); showHud(d > 0 ? 'fwd10' : 'back10', (d > 0 ? '+' : '') + d + ' s'); wake(); }

      function paint() {
        var d = dur(), c = cur();
        if (!dragging) {
          var f = d ? Math.min(1, c / d) : 0;
          barPos.style.width = f * 100 + '%';
          knob.style.insetInlineStart = f * 100 + '%';
          curT.textContent = clock(c);
        }
        totT.textContent = clock(d);
        var b = 0;
        try { if (video.buffered.length) b = video.buffered.end(video.buffered.length - 1) + ((session && session.offset) || 0); } catch (_) {}
        barBuf.style.width = d ? Math.min(100, b / d * 100) + '%' : '0%';
      }

      // ---- seek bar
      function fracOf(e) {
        var r = bar.getBoundingClientRect();
        var f = (e.clientX - r.left) / r.width;
        return Math.min(1, Math.max(0, f));
      }
      bar.addEventListener('pointerdown', function (e) {
        if (locked) return;
        dragging = true;
        try { bar.setPointerCapture(e.pointerId); } catch (_) {}
        move(e);
      });
      function move(e) {
        if (!dragging) return;
        var f = fracOf(e), d = dur();
        barPos.style.width = f * 100 + '%';
        knob.style.insetInlineStart = f * 100 + '%';
        curT.textContent = clock(f * d);
        tip.textContent = clock(f * d);
        var br = bar.getBoundingClientRect();
        tip.style.left = br.left + f * br.width + 'px';
        tip.classList.remove('hidden');
      }
      bar.addEventListener('pointermove', move);
      bar.addEventListener('pointerup', function (e) {
        if (!dragging) return;
        var f = fracOf(e);
        dragging = false;
        tip.classList.add('hidden');
        seekTo(f * dur());
        wake();
      });
      bar.addEventListener('pointercancel', function () { dragging = false; tip.classList.add('hidden'); });
      bar.addEventListener('keydown', function (e) {
        if (e.key === 'ArrowRight') { seekBy(10); e.preventDefault(); } else if (e.key === 'ArrowLeft') { seekBy(-10); e.preventDefault(); }
      });

      // ---- touch gestures: tap, double tap to seek, hold for speed, swipe for seek / volume / brightness, pinch to fill
      var tapTimer = 0, lastTap = { t: 0, side: 0 };
      var g = null;
      function side(x) { var w = root.clientWidth; return x < w * 0.38 ? -1 : x > w * 0.62 ? 1 : 0; }
      function toggleControls() {
        if (root.classList.contains('idle')) wake(); else { root.classList.add('idle'); clearTimeout(idleTimer); }
      }
      surface.addEventListener('touchstart', function (e) {
        if (locked) { root.classList.toggle('idle'); return; }
        if (e.touches.length === 2) {
          var a = e.touches[0], b = e.touches[1];
          g = { pinch: Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY), done: false };
          clearTimeout(g.hold);
          return;
        }
        var p = e.touches[0];
        g = { x: p.clientX, y: p.clientY, t: Date.now(), mode: '', side: side(p.clientX), base: cur(), vol: video.volume, br: bright, held: false, moved: false };
        if (PS.gestures) {
          g.hold = setTimeout(function () {
            if (g && !g.moved && !g.mode) { g.held = true; video.playbackRate = PS.held; showHud('speed', PS.held + '×'); }
          }, 450);
        }
      }, { passive: true });
      surface.addEventListener('touchmove', function (e) {
        if (!g || locked) return;
        if (g.pinch) {
          if (e.touches.length !== 2 || g.done) return;
          var a = e.touches[0], b = e.touches[1];
          var r = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) / g.pinch;
          if (r > 1.2 && fit !== 'cover') { fit = 'contain'; cycleFit(); g.done = true; }
          else if (r < 0.82 && fit !== 'contain') { fit = 'fill'; cycleFit(); g.done = true; }
          e.preventDefault();
          return;
        }
        var p = e.touches[0], dx = p.clientX - g.x, dy = p.clientY - g.y;
        if (!g.mode && (Math.abs(dx) > 14 || Math.abs(dy) > 14)) {
          g.moved = true; clearTimeout(g.hold);
          if (!PS.gestures) return;
          g.mode = Math.abs(dx) > Math.abs(dy) ? 'seek' : (g.side === 1 ? 'vol' : g.side === -1 ? 'bri' : 'none');
        }
        if (!g.mode) return;
        e.preventDefault();
        var h = root.clientHeight || 600, w = root.clientWidth || 360;
        if (g.mode === 'seek') {
          g.target = Math.max(0, Math.min(dur() || 1e9, g.base + dx / w * 120));
          showHud(g.target >= g.base ? 'fwd10' : 'back10', clock(g.target) + ' (' + (g.target >= g.base ? '+' : '−') + Math.abs(Math.round(g.target - g.base)) + ' s)');
        } else if (g.mode === 'vol') setVolume(g.vol - dy / h * 1.4);
        else if (g.mode === 'bri') setBright(g.br - dy / h * 1.4);
      }, { passive: false });
      surface.addEventListener('touchend', function (e) {
        if (!g) return;
        var s = g; clearTimeout(s.hold);
        if (s.pinch) { if (e.touches.length === 0) g = null; return; }
        g = null;
        if (locked) return;
        if (s.held) { video.playbackRate = speed; hud.classList.add('hidden'); return; }
        if (s.mode === 'seek' && s.target != null) { seekTo(s.target); return; }
        if (s.moved) return;
        var now = Date.now();
        if (PS.gestures && now - lastTap.t < 300 && lastTap.side === s.side) {
          clearTimeout(tapTimer); lastTap.t = 0;
          if (s.side === 0) togglePlay(); else seekBy(s.side * 10);
          return;
        }
        lastTap = { t: now, side: s.side };
        clearTimeout(tapTimer);
        tapTimer = setTimeout(toggleControls, PS.gestures ? 300 : 0);
      });
      surface.addEventListener('touchcancel', function () { if (g) { clearTimeout(g.hold); if (g.held) video.playbackRate = speed; } g = null; });
      // mouse: click shows / hides the controls, double click is fullscreen
      surface.addEventListener('click', function (e) {
        if (e.pointerType === 'touch' || (e.sourceCapabilities && e.sourceCapabilities.firesTouchEvents)) return;
        if (locked) { root.classList.toggle('idle'); return; }
        toggleControls();
      });
      surface.addEventListener('dblclick', function (e) { if (!(e.sourceCapabilities && e.sourceCapabilities.firesTouchEvents)) toggleFs(); });
      root.addEventListener('pointermove', function (e) { if (e.pointerType === 'mouse') wake(); });
      unlockBtn.addEventListener('click', function () { setLock(false); });
      playBtn.addEventListener('click', function () { togglePlay(); wake(); });
      root.addEventListener('keydown', function (e) {
        if (locked) return;
        if (e.key === ' ' || e.key === 'k') { togglePlay(); e.preventDefault(); }
        else if (e.key === 'ArrowRight') seekBy(10);
        else if (e.key === 'ArrowLeft') seekBy(-10);
        else if (e.key === 'ArrowUp') setVolume(video.volume + 0.1);
        else if (e.key === 'ArrowDown') setVolume(video.volume - 0.1);
        else if (e.key === 'f') toggleFs();
        else if (e.key === 'm') { video.muted = !video.muted; showHud('vol', video.muted ? '0%' : Math.round(video.volume * 100) + '%'); }
      });
      root.tabIndex = -1;
      root.focus({ preventScroll: true });

      function report(kind) {
        if (!session) return;
        var body = {
          ItemId: session.item.Id, MediaSourceId: session.ms.Id, PlaySessionId: session.playSessionId, PositionTicks: ticks(),
          IsPaused: video.paused, PlayMethod: session.method, AudioStreamIndex: session.audio, SubtitleStreamIndex: session.sub, CanSeek: true,
        };
        var path = kind === 'Start' ? '/Sessions/Playing' : kind === 'Progress' ? '/Sessions/Playing/Progress' : '/Sessions/Playing/Stopped';
        api(path, { method: 'POST', body: body }).catch(function () {});
      }

      // ---- loading a title
      function load(it, start, ch) {
        item = it;
        titleB.textContent = it.Type === 'Episode' ? (it.SeriesName || '') : (it.Name || '');
        titleS.textContent = it.Type === 'Episode' ? epCode(it) + ' · ' + (it.Name || '') : (it.ProductionYear || '');
        nextBtn.classList.toggle('hidden', idx >= queue.length - 1);
        msg.textContent = t('player.loading');
        msg.classList.remove('hidden');
        skipBtn.classList.add('hidden');
        nextCard.classList.add('hidden');
        clearTimeout(nextTimer); nextCancelled = false; segs = [];
        destroyHls();
        ch = ch || {};
        var maxBr = qual || 120000000;
        var wantTranscode = ch.forceTranscode || forceTranscode[it.Id];
        return Promise.all([capabilities(), hlsNative ? Promise.resolve(null) : (hasMse ? loadHlsJs() : Promise.resolve(null))]).then(function (pre) {
          var HlsJs = pre[1];
          var hlsOk = hlsNative || !!HlsJs;
          var body = {
            UserId: uid(), StartTimeTicks: start || 0, MediaSourceId: ch.mediaSourceId || undefined,
            AudioStreamIndex: ch.audio != null ? ch.audio : undefined, SubtitleStreamIndex: ch.sub != null ? ch.sub : undefined,
            MaxStreamingBitrate: maxBr, EnableDirectPlay: !wantTranscode, EnableDirectStream: true, EnableTranscoding: true,
            AllowVideoStreamCopy: true, AllowAudioStreamCopy: true, AutoOpenLiveStream: true, DeviceProfile: profile(pre[0], maxBr, hlsOk),
          };
          return api('/Items/' + it.Id + '/PlaybackInfo?' + q({ userId: uid() }), { method: 'POST', body: body }).then(function (info) {
            var ms = (info.MediaSources || [])[0];
            if (!ms) throw new Error(t('player.error'));
            var defAudio = ms.DefaultAudioStreamIndex;
            var wantAudio = ch.audio != null ? ch.audio : defAudio;
            var wantSub = ch.sub != null ? ch.sub : (ms.DefaultSubtitleStreamIndex != null ? ms.DefaultSubtitleStreamIndex : -1);
            var subStream = (ms.MediaStreams || []).filter(function (s) { return s.Type === 'Subtitle' && s.Index === wantSub; })[0];
            var needsBurn = subStream && subStream.DeliveryMethod === 'Encode';
            var direct = !wantTranscode && ms.SupportsDirectPlay && (wantAudio == null || wantAudio === defAudio) && !needsBurn && !(qual && ms.Bitrate && ms.Bitrate > qual);
            var url, offset = 0, isHls = false;
            if (direct) {
              url = BASE + '/Videos/' + it.Id + '/stream.' + (ms.Container || 'mp4').split(',')[0] + '?' + q({ static: true, mediaSourceId: ms.Id, playSessionId: info.PlaySessionId, Tag: ms.ETag });
            } else if (ms.TranscodingUrl) {
              url = BASE + noToken(ms.TranscodingUrl);
              isHls = ms.TranscodingSubProtocol === 'hls';
              if (!isHls) offset = (start || 0) / TICKS; // a progressive transcode begins at the start time
            } else {
              throw new Error(t('player.error'));
            }
            session = { item: it, ms: ms, playSessionId: info.PlaySessionId, method: direct ? 'DirectPlay' : 'Transcode', audio: wantAudio, sub: wantSub, offset: offset, hls: isHls };
            Array.prototype.slice.call(video.querySelectorAll('track')).forEach(function (tr) { tr.remove(); });
            (ms.MediaStreams || []).forEach(function (s) {
              if (s.Type !== 'Subtitle' || s.DeliveryMethod !== 'External' || !s.DeliveryUrl) return;
              var tr = el('track', { kind: 'subtitles', label: s.DisplayTitle || s.Language || ('#' + s.Index), srclang: (s.Language || 'und').slice(0, 3), src: (s.IsExternalUrl ? s.DeliveryUrl : BASE + noToken(s.DeliveryUrl)), 'data-index': s.Index });
              tr.addEventListener('load', applyDelay);
              video.append(tr);
            });
            var seekOnStart = (direct || isHls) && start ? start / TICKS : 0;
            function ready() {
              if (seekOnStart) video.currentTime = seekOnStart;
              showSub(wantSub);
              video.playbackRate = speed;
              var p = video.play();
              if (p && p.catch) p.catch(function () {});
            }
            if (isHls && !hlsNative && HlsJs) {
              hls = new HlsJs({ maxBufferLength: 40, backBufferLength: 20, startPosition: seekOnStart || -1, enableWorker: true });
              hls.on(HlsJs.Events.ERROR, function (_e, data) {
                if (!data || !data.fatal) return;
                if (data.type === HlsJs.ErrorTypes.NETWORK_ERROR) hls.startLoad();
                else if (data.type === HlsJs.ErrorTypes.MEDIA_ERROR) hls.recoverMediaError();
                else fail();
              });
              hls.on(HlsJs.Events.MANIFEST_PARSED, function () { showSub(wantSub); var p = video.play(); if (p && p.catch) p.catch(function () {}); });
              hls.loadSource(url);
              hls.attachMedia(video);
              video.playbackRate = speed;
            } else {
              video.src = url;
              video.addEventListener('loadedmetadata', function once() { video.removeEventListener('loadedmetadata', once); ready(); });
            }
            fetchSegments(it);
            mediaSession(it);
            report('Start');
            clearInterval(progressTimer);
            progressTimer = setInterval(function () { report('Progress'); }, 10000);
          });
        }).catch(function (e) {
          msg.textContent = e.message || t('player.error');
          msg.classList.remove('hidden');
        });
      }
      function fail() {
        msg.textContent = t('player.error');
        msg.classList.remove('hidden');
      }
      /** Picture is missing or the format is refused: ask Jellyfin for an H.264 transcode, keeping the position. */
      function fallback() {
        if (!session || session.method !== 'DirectPlay') return false;
        var s = session, at = ticks();
        forceTranscode[s.item.Id] = true;
        session = null;
        toast(t('pl.fallback'));
        load(s.item, at, { mediaSourceId: s.ms.Id, audio: s.audio, sub: s.sub, forceTranscode: true });
        return true;
      }
      function fetchSegments(it) {
        api('/MediaSegments/' + it.Id).then(function (r) {
          if (item !== it) return;
          segs = ((r && r.Items) || []).filter(function (s) { return /^(Intro|Recap|Outro|Preview)$/.test(s.Type) && s.EndTicks > s.StartTicks; })
            .map(function (s) { return { type: s.Type, from: s.StartTicks / TICKS, to: s.EndTicks / TICKS, done: false }; });
        }).catch(function () {});
      }
      function mediaSession(it) {
        if (!('mediaSession' in navigator) || typeof MediaMetadata === 'undefined') return;
        try {
          navigator.mediaSession.metadata = new MediaMetadata({
            title: it.Name || '', artist: it.Type === 'Episode' ? (it.SeriesName || '') : String(it.ProductionYear || ''),
            artwork: primaryImg(it, 300) ? [{ src: location.origin + primaryImg(it, 300), sizes: '200x300', type: 'image/jpeg' }] : [],
          });
          navigator.mediaSession.setActionHandler('play', function () { togglePlay(); });
          navigator.mediaSession.setActionHandler('pause', function () { togglePlay(); });
          navigator.mediaSession.setActionHandler('seekbackward', function () { seekBy(-10); });
          navigator.mediaSession.setActionHandler('seekforward', function () { seekBy(10); });
          navigator.mediaSession.setActionHandler('nexttrack', idx < queue.length - 1 ? function () { advance(); } : null);
        } catch (_) {}
      }

      // ---- subtitles
      function showSub(index) {
        Array.prototype.forEach.call(video.textTracks, function (tt, i) {
          var tr = video.querySelectorAll('track')[i];
          tt.mode = tr && +tr.getAttribute('data-index') === index ? 'showing' : 'disabled';
        });
        applyDelay();
      }
      function applyDelay() {
        Array.prototype.forEach.call(video.textTracks, function (tt) {
          if (!tt.cues) return;
          Array.prototype.forEach.call(tt.cues, function (c) {
            if (c._s === undefined) { c._s = c.startTime; c._e = c.endTime; }
            c.startTime = Math.max(0, c._s + subDelay);
            c.endTime = Math.max(0.01, c._e + subDelay);
          });
        });
      }

      // ---- skip intro / credits, next episode
      function onTime() {
        paint();
        var c = cur(), d = dur();
        var seg = null;
        for (var i = 0; i < segs.length; i++) if (c >= segs[i].from && c < segs[i].to - 1) { seg = segs[i]; break; }
        var hasNext = idx < queue.length - 1;
        if (seg && PS.skip !== 'off') {
          var credits = seg.type === 'Outro';
          if (PS.skip === 'auto' && !seg.done && (!credits || (hasNext && PS.autonext))) {
            seg.done = true;
            if (credits) advance(); else seekTo(seg.to);
            return;
          }
          skipBtn.textContent = t(credits ? 'pl.skipcredits' : seg.type === 'Intro' ? 'pl.skipintro' : seg.type === 'Recap' ? 'pl.skiprecap' : 'pl.skippreview');
          skipBtn.onclick = function () { if (credits && hasNext) advance(); else seekTo(seg.to); };
          skipBtn.classList.remove('hidden');
        } else skipBtn.classList.add('hidden');
        // up next
        if (hasNext && PS.autonext && !nextCancelled && d > 90 && d - c <= 18 && d - c > 0.5 && nextCard.classList.contains('hidden')) showNext();
        else if (!nextCard.classList.contains('hidden') && (d - c > 22 || nextCancelled)) { nextCard.classList.add('hidden'); clearTimeout(nextTimer); }
      }
      function showNext() {
        var n = queue[idx + 1], left = Math.max(3, Math.min(10, Math.floor(dur() - cur()) - 1));
        nextCard.textContent = '';
        var label = el('b');
        nextCard.append(el('small', null, t('player.next')), el('span', null, n.Type === 'Episode' ? epCode(n) + ' · ' + (n.Name || '') : (n.Name || '')), label,
          el('div', { class: 'btn-row' }, btn(t('pl.playnow'), 'next', function () { advance(); }, 'btn-primary'),
            btn(t('pl.cancel'), null, function () { nextCancelled = true; nextCard.classList.add('hidden'); clearTimeout(nextTimer); })));
        nextCard.classList.remove('hidden');
        (function tick() {
          label.textContent = t('pl.nextin', { n: left });
          if (left <= 0) { advance(); return; }
          left -= 1;
          nextTimer = setTimeout(tick, 1000);
        })();
      }
      function advance() {
        clearTimeout(nextTimer);
        if (idx >= queue.length - 1) { close(); return; }
        report('Stopped');
        idx += 1;
        session = null;
        load(queue[idx], 0, {});
      }

      // ---- video events
      video.addEventListener('timeupdate', onTime);
      video.addEventListener('durationchange', paint);
      video.addEventListener('progress', paint);
      video.addEventListener('play', function () { playBtn.innerHTML = svg('pause'); });
      video.addEventListener('pause', function () { playBtn.innerHTML = svg('play'); report('Progress'); root.classList.remove('idle'); });
      video.addEventListener('playing', function () {
        msg.classList.add('hidden'); wake(); playBtn.innerHTML = svg('pause');
        // sound but no picture: the browser cannot decode this video, so let Jellyfin transcode it
        clearTimeout(checkTimer);
        checkTimer = setTimeout(function () {
          if (!session || session.method !== 'DirectPlay' || video.paused || video.currentTime < 0.4) return;
          var hasVideo = (session.ms.MediaStreams || []).some(function (s) { return s.Type === 'Video'; });
          var qv = video.getVideoPlaybackQuality ? video.getVideoPlaybackQuality() : null;
          if (hasVideo && (video.videoWidth === 0 || (qv && qv.totalVideoFrames === 0))) fallback();
        }, 2500);
      });
      video.addEventListener('waiting', function () { msg.textContent = t('player.loading'); msg.classList.remove('hidden'); });
      video.addEventListener('ended', function () {
        if (idx < queue.length - 1 && PS.autonext) advance();
        else if (idx < queue.length - 1) root.classList.remove('idle');
        else close();
      });
      video.addEventListener('error', function () { if (!fallback()) fail(); });

      // ---- menu: audio, subtitles, quality, speed, subtitle look
      function chips(list, isOn, onPick) {
        return el('div', { class: 'p-chips' }, list.map(function (x) {
          return el('button', { type: 'button', class: isOn(x) ? 'on' : '', onclick: function () { onPick(x); } }, x.label);
        }));
      }
      function toggleMenu() {
        if (menu) { menu.remove(); menu = null; wake(); return; }
        if (!session) return;
        menu = el('div', { class: 'p-menu' });
        root.append(menu);
        renderMenu();
      }
      function renderMenu() {
        if (!menu) return;
        menu.textContent = '';
        var streams = session.ms.MediaStreams || [];
        var audios = streams.filter(function (s) { return s.Type === 'Audio'; });
        var subs = streams.filter(function (s) { return s.Type === 'Subtitle'; });
        function name(s) { return s.DisplayTitle || s.Language || ('#' + s.Index); }
        function reload(over) {
          var at = ticks(), cur0 = session;
          toggleMenu();
          report('Stopped');
          session = null;
          load(cur0.item, at, Object.assign({ mediaSourceId: cur0.ms.Id, audio: cur0.audio, sub: cur0.sub }, over));
        }
        if (audios.length > 1) {
          menu.append(el('h4', null, t('lbl.audio')));
          audios.forEach(function (s) {
            menu.append(el('button', { type: 'button', class: s.Index === session.audio ? 'on' : '', onclick: function () { reload({ audio: s.Index }); } }, name(s)));
          });
        }
        menu.append(el('h4', null, t('lbl.subs')));
        [{ Index: -1, DisplayTitle: t('lbl.off') }].concat(subs).forEach(function (s) {
          menu.append(el('button', { type: 'button', class: s.Index === session.sub ? 'on' : '', onclick: function () {
            var cur0 = session;
            var target = streams.filter(function (x) { return x.Index === s.Index; })[0];
            var wasBurn = (streams.filter(function (x) { return x.Index === cur0.sub; })[0] || {}).DeliveryMethod === 'Encode';
            if ((s.Index === -1 || (target && target.DeliveryMethod === 'External')) && !wasBurn) {
              cur0.sub = s.Index; showSub(s.Index); report('Progress'); renderMenu();
              return;
            }
            reload({ sub: s.Index });
          } }, name(s)));
        });
        menu.append(el('h4', null, t('pl.subdelay')), el('div', { class: 'p-stepper' },
          el('button', { type: 'button', onclick: function () { subDelay = Math.round((subDelay - 0.5) * 10) / 10; applyDelay(); renderMenu(); } }, '−'),
          el('span', null, (subDelay > 0 ? '+' : '') + subDelay.toFixed(1) + ' s'),
          el('button', { type: 'button', onclick: function () { subDelay = Math.round((subDelay + 0.5) * 10) / 10; applyDelay(); renderMenu(); } }, '+')));
        menu.append(el('h4', null, t('pl.subsize')), chips([70, 100, 130, 170].map(function (n) { return { v: n, label: n + '%' }; }),
          function (x) { return PS.subSize === x.v; }, function (x) { PS.subSize = x.v; savePS(); cueStyle(); renderMenu(); }));
        menu.append(el('h4', null, t('pl.subcolor')), chips([['#ffffff', t('pl.c.white')], ['#ffe14d', t('pl.c.yellow')], ['#7be0ff', t('pl.c.cyan')]].map(function (c) { return { v: c[0], label: c[1] }; }),
          function (x) { return PS.subColor === x.v; }, function (x) { PS.subColor = x.v; savePS(); cueStyle(); renderMenu(); }));
        menu.append(el('h4', null, t('pl.subbg')), chips([['shadow', t('pl.bg.shadow')], ['box', t('pl.bg.box')], ['none', t('pl.bg.none')]].map(function (c) { return { v: c[0], label: c[1] }; }),
          function (x) { return PS.subBg === x.v; }, function (x) { PS.subBg = x.v; savePS(); cueStyle(); renderMenu(); }));
        menu.append(el('h4', null, t('pl.quality')), chips(QUALITIES.map(function (b) { return { v: b, label: qualityLabel(b) }; }),
          function (x) { return qual === x.v; }, function (x) { qual = x.v; reload({}); }));
        menu.append(el('h4', null, t('pl.speed')), chips([0.5, 0.75, 1, 1.25, 1.5, 2].map(function (n) { return { v: n, label: n + '×' }; }),
          function (x) { return speed === x.v; }, function (x) { setSpeed(x.v); renderMenu(); }));
      }
      speedBtn.addEventListener('click', function () {
        var steps = [1, 1.25, 1.5, 2, 0.5, 0.75];
        setSpeed(steps[(steps.indexOf(speed) + 1) % steps.length]);
        showHud('speed', speed + '×');
        wake();
      });

      load(item, startTicks, choice);
    }

    return { open: open };
  })();

  // ------------------------------------------------------------------ start

  function fatal(e) {
    var root = document.getElementById('app');
    root.textContent = '';
    var msg = e && e.status === 404 ? t('err.link') : t('err.server');
    root.append(el('div', { class: 'empty', style: 'min-height:100vh;display:grid;place-content:center;gap:10px' },
      el('img', { src: 'logo.svg', alt: '', width: 56, height: 56, style: 'margin:0 auto;border-radius:14px' }),
      el('h3', null, msg), el('p', { class: 'small dim' }, e && e.message ? e.message : ''),
      el('div', { class: 'btn-row', style: 'justify-content:center' }, btn(t('act.retry'), null, function () { location.reload(); }, 'btn-primary'))));
  }

  var hiddenAt = 0;
  function boot() {
    applyLang();
    var wait = window.NativeInterface && !window.NativeShell ? waitFor(function () { return !!window.NativeShell; }, 3000) : Promise.resolve();
    wait.then(function () {
      return Promise.all([api('/aurel/api/info'), api('/Users/Me'), api('/System/Info/Public')]);
    }).then(function (r) {
      S.info = r[0];
      S.user = r[1];
      S.server = r[2];
      document.title = 'Aurel · ' + (S.server.ServerName || '');
      registerWithApp();
      shell();
      window.addEventListener('hashchange', function () { route(false); });
      document.addEventListener('visibilitychange', function () {
        if (document.hidden) { hiddenAt = Date.now(); return; }
        // back from the Jellyfin app's player: show the new watch progress
        if (hiddenAt && Date.now() - hiddenAt > 3000 && !overlays.length) route(true);
        hiddenAt = 0;
      });
      route(false);
    }).catch(fatal);
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
})();
