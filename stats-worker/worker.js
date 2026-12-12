// Anonymous usage stats for Jellyarr. Stores no IP address and nothing user specific.
// Deploy: see README.md. Secret ADMIN_KEY protects the dashboard.
const j = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { 'content-type': 'application/json', 'access-control-allow-origin': '*' } });
const clip = (v, n) => String(v ?? '').slice(0, n);
const num = v => Math.max(0, Math.min(1e9, Number(v) || 0));
const list = (v, n) => Array.isArray(v) ? v.slice(0, 16).map(x => clip(x, 20)).join(',') : '';

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (req.method === 'POST' && url.pathname === '/p') {
      let b; try { b = await req.json(); } catch { return j({ ok: false }, 400); }
      const id = clip(b.id, 40);
      if (!/^[0-9a-f-]{36}$/.test(id)) return j({ ok: false }, 400);
      const now = Date.now(), day = new Date(now).toISOString().slice(0, 10);
      const model = clip(b.model, 60);
      if (/^robolectric/i.test(model)) return j({ ok: true }); // unit tests of the app, not a phone
      const code = clip(b.code, 40) || model.slice(model.indexOf(' ') + 1);
      await env.DB.batch([
        env.DB.prepare(`INSERT INTO installs (id,first_seen,last_seen,vc,vn,sdk,abi,model,lang,country,svc,stremio,
            brand,code,mname,dev,rel,patch,cores,ram,disk,dfree,scr,dpi,tv,theme,inst)
          VALUES (?1,?2,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25,?26)
          ON CONFLICT(id) DO UPDATE SET last_seen=?2,vc=?3,vn=?4,sdk=?5,abi=?6,model=?7,lang=?8,country=?9,svc=?10,stremio=?11,
            brand=?12,code=?13,mname=?14,dev=?15,rel=?16,patch=?17,cores=?18,ram=?19,disk=?20,dfree=?21,scr=?22,dpi=?23,tv=?24,theme=?25,inst=?26`)
          .bind(id, now, num(b.vc), clip(b.vn, 20), num(b.sdk), clip(b.abi, 20), model, clip(b.lang, 8), clip(req.cf?.country, 4),
            list(b.svc), b.stremio ? 1 : 0,
            clip(b.brand, 30), code, clip(b.mname, 60), clip(b.dev, 40), clip(b.rel, 12), clip(b.patch, 12), num(b.cores),
            num(b.ram), num(b.disk), num(b.dfree), clip(b.scr, 12), num(b.dpi), b.tv ? 1 : 0, clip(b.theme, 12), list(b.inst)),
        env.DB.prepare('INSERT OR IGNORE INTO daily (day,id) VALUES (?1,?2)').bind(day, id),
      ]);
      return j({ ok: true });
    }
    if (url.pathname === '/stats' || url.pathname === '/dashboard') {
      if (!env.ADMIN_KEY || url.searchParams.get('key') !== env.ADMIN_KEY) return new Response('forbidden', { status: 403 });
      const now = Date.now(), m30 = now - 30 * 864e5;
      const one = async (q, ...a) => (await env.DB.prepare(q).bind(...a).first()) || {};
      const all = async (q, ...a) => (await env.DB.prepare(q).bind(...a).all()).results || [];
      // Name a phone is sold under: what the app reported, else the table built from Google's device list, else the model code.
      const NAME = `COALESCE(NULLIF(i.mname,''), n.name, i.model)`;
      const FROM = `FROM installs i LEFT JOIN device_names n ON n.model = lower(i.code)`;
      const group = (expr, where, order, limit) =>
        all(`SELECT ${expr} k, COUNT(*) n ${FROM} WHERE i.last_seen>?1 ${where} GROUP BY k ORDER BY ${order || 'n DESC'} LIMIT ${limit || 15}`, m30);
      const d = {
        online_now: (await one('SELECT COUNT(*) n FROM installs WHERE last_seen>?', now - 10 * 60e3)).n,
        active_24h: (await one('SELECT COUNT(*) n FROM installs WHERE last_seen>?', now - 864e5)).n,
        active_7d: (await one('SELECT COUNT(*) n FROM installs WHERE last_seen>?', now - 7 * 864e5)).n,
        active_30d: (await one('SELECT COUNT(*) n FROM installs WHERE last_seen>?', m30)).n,
        total_installs: (await one('SELECT COUNT(*) n FROM installs')).n,
        new_7d: (await one('SELECT COUNT(*) n FROM installs WHERE first_seen>?', now - 7 * 864e5)).n,
        stremio_30d: (await one('SELECT COUNT(*) n FROM installs WHERE stremio=1 AND last_seen>?', m30)).n,
        versions: await group('i.vn', ''),
        android: await group(`COALESCE(NULLIF(i.rel,''), 'SDK ' || i.sdk)`, ''),
        models: await all(`SELECT ${NAME} k, i.code c, COUNT(*) n ${FROM} WHERE i.last_seen>? GROUP BY lower(i.code), k ORDER BY n DESC LIMIT 25`, m30),
        brands: (await all(`SELECT MIN(b) k, COUNT(*) n FROM (SELECT COALESCE(NULLIF(i.brand,''), substr(i.model, 1, instr(i.model || ' ', ' ') - 1)) b ${FROM} WHERE i.last_seen>?) GROUP BY lower(b) ORDER BY n DESC LIMIT 15`, m30))
          .map(r => ({ ...r, k: r.k === r.k.toLowerCase() ? r.k.charAt(0).toUpperCase() + r.k.slice(1) : r.k })),
        countries: await group('i.country', ''),
        languages: await group('i.lang', '', '', 10),
        abis: await group('i.abi', ''),
        cores: await group(`CASE WHEN i.cores>0 THEN i.cores || ' cores' END`, 'AND i.cores>0', 'MIN(i.cores)', 10),
        ram: await group(`CASE WHEN i.ram<=0 THEN NULL WHEN i.ram<=2500 THEN '2 GB or less' WHEN i.ram<=4500 THEN '3-4 GB' WHEN i.ram<=6500 THEN '6 GB' WHEN i.ram<=8500 THEN '8 GB' WHEN i.ram<=12500 THEN '10-12 GB' ELSE '16 GB or more' END`, 'AND i.ram>0', 'MIN(i.ram)'),
        storage: await group(`CASE WHEN i.disk<=0 THEN NULL WHEN i.disk<=32 THEN '32 GB or less' WHEN i.disk<=64 THEN '64 GB' WHEN i.disk<=128 THEN '128 GB' WHEN i.disk<=256 THEN '256 GB' ELSE '512 GB or more' END`, 'AND i.disk>0', 'MIN(i.disk)'),
        free_space: await group(`CASE WHEN i.dfree<5 THEN 'under 5 GB' WHEN i.dfree<20 THEN '5-20 GB' WHEN i.dfree<60 THEN '20-60 GB' ELSE '60 GB or more' END`, 'AND i.disk>0', 'MIN(i.dfree)'),
        screens: await group('i.scr', "AND i.scr<>''", '', 10),
        form: await group(`CASE WHEN i.tv=1 THEN 'TV / box' ELSE 'Phone / tablet' END`, 'AND i.dpi>0'),
        themes: await group('i.theme', "AND i.theme<>''", '', 10),
        daily: await all('SELECT day k, COUNT(*) n FROM daily GROUP BY day ORDER BY day DESC LIMIT 30'),
        recent: await all(`SELECT ${NAME} name, i.code, i.vn, COALESCE(NULLIF(i.rel,''), 'SDK ' || i.sdk) android, i.country, i.ram, i.disk, i.last_seen ${FROM} WHERE i.last_seen>? ORDER BY i.last_seen DESC LIMIT 20`, now - 10 * 60e3),
      };
      const count = rows => { const c = {}; for (const r of rows) for (const s of (r.v || '').split(',').filter(Boolean)) c[s] = (c[s] || 0) + 1; return Object.entries(c).sort((a, b) => b[1] - a[1]).map(([k, n]) => ({ k, n })); };
      d.services = count(await all('SELECT svc v FROM installs WHERE last_seen>?', m30));
      d.installed = count(await all('SELECT inst v FROM installs WHERE last_seen>? AND inst IS NOT NULL', m30));
      if (url.pathname === '/stats') return j(d);
      return new Response(page(d), { headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' } });
    }
    return new Response('Jellyarr stats', { status: 404 });
  },
};

function page(d) {
  const esc = s => String(s ?? '-').replace(/[&<>]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]));
  const tbl = (t, rows) => { const m = Math.max(1, ...rows.map(r => r.n)); return `<section><h3>${t}</h3>${rows.map(r => `<div class=r><span>${esc(r.k)}${r.c && r.c !== r.k ? ` <small dir=ltr>${esc(r.c)}</small>` : ''}</span><i style="width:${Math.round(r.n / m * 100)}%"></i><b>${r.n}</b></div>`).join('') || '<p>-</p>'}</section>`; };
  const tile = (t, v) => `<div class=t><b>${v ?? 0}</b><span>${t}</span></div>`;
  const gb = mb => mb > 0 ? Math.round(mb / 1024) + ' GB' : '-';
  const recent = `<section><h3>متصلون الآن</h3>${d.recent.map(r => `<div class=r><span>${esc(r.name)} <small dir=ltr>${esc(r.code)}</small></span><b dir=ltr>${esc(r.vn)} · Android ${esc(r.android)} · ${esc(r.country || '-')} · ${gb(r.ram)}/${r.disk ? r.disk + ' GB' : '-'}</b></div>`).join('') || '<p>-</p>'}</section>`;
  return `<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><meta http-equiv=refresh content=60>
<title>Jellyarr stats</title><style>
:root{--bg:#fff;--fg:#1a1a1a;--card:#f3f4f6;--ac:#6d5ef5}@media(prefers-color-scheme:dark){:root{--bg:#111;--fg:#eee;--card:#1d1d22}}
body{margin:0;padding:16px;background:var(--bg);color:var(--fg);font:15px system-ui;max-width:900px;margin:auto}
.g{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:10px}.t{background:var(--card);border-radius:12px;padding:14px}.t b{font-size:28px;display:block}.t span{opacity:.7;font-size:13px}
section{background:var(--card);border-radius:12px;padding:12px 14px;margin-top:12px}h3{margin:0 0 8px}small{opacity:.55;font-size:12px;margin-inline-start:4px}
.r{position:relative;display:flex;justify-content:space-between;gap:10px;padding:4px 6px;margin:2px 0}.r i{position:absolute;left:0;top:0;bottom:0;background:var(--ac);opacity:.18;border-radius:6px}.r span,.r b{position:relative}.r b{font-weight:600;font-size:13px;text-align:end}
</style><h2>Jellyarr</h2><div class=g>${tile('متصل الآن (10 د)', d.online_now)}${tile('نشط 24 ساعة', d.active_24h)}${tile('نشط 7 أيام', d.active_7d)}${tile('نشط 30 يوم', d.active_30d)}${tile('إجمالي التثبيتات', d.total_installs)}${tile('جديد (7 أيام)', d.new_7d)}${tile('Stremio (30 يوم)', d.stremio_30d)}</div>
${recent}${tbl('الهواتف (30 يوم)', d.models)}${tbl('الشركات', d.brands)}${tbl('النسخ (30 يوم)', d.versions)}${tbl('أندرويد', d.android)}${tbl('معمارية المعالج', d.abis)}${tbl('أنوية المعالج', d.cores)}${tbl('الذاكرة (RAM)', d.ram)}${tbl('مساحة التخزين', d.storage)}${tbl('المساحة الحرة', d.free_space)}${tbl('الشاشات', d.screens)}${tbl('نوع الجهاز', d.form)}${tbl('الخدمات العاملة', d.services)}${tbl('الخدمات المثبتة', d.installed)}${tbl('المظهر', d.themes)}${tbl('الدول', d.countries)}${tbl('اللغات', d.languages)}${tbl('نشطون يوميًا', d.daily)}`;
}
