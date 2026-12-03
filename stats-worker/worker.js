// Anonymous usage stats for Jellyarr. Stores no IP address and nothing user specific.
// Deploy: see README.md. Secret ADMIN_KEY protects the dashboard.
const j = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { 'content-type': 'application/json', 'access-control-allow-origin': '*' } });
const clip = (v, n) => String(v ?? '').slice(0, n);

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (req.method === 'POST' && url.pathname === '/p') {
      let b; try { b = await req.json(); } catch { return j({ ok: false }, 400); }
      const id = clip(b.id, 40);
      if (!/^[0-9a-f-]{36}$/.test(id)) return j({ ok: false }, 400);
      const now = Date.now(), day = new Date(now).toISOString().slice(0, 10);
      const svc = Array.isArray(b.svc) ? b.svc.slice(0, 12).map(x => clip(x, 20)).join(',') : '';
      await env.DB.batch([
        env.DB.prepare(`INSERT INTO installs (id,first_seen,last_seen,vc,vn,sdk,abi,model,lang,country,svc,stremio)
          VALUES (?1,?2,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11)
          ON CONFLICT(id) DO UPDATE SET last_seen=?2,vc=?3,vn=?4,sdk=?5,abi=?6,model=?7,lang=?8,country=?9,svc=?10,stremio=?11`)
          .bind(id, now, Number(b.vc) || 0, clip(b.vn, 20), Number(b.sdk) || 0, clip(b.abi, 20), clip(b.model, 60), clip(b.lang, 8), clip(req.cf?.country, 4), svc, b.stremio ? 1 : 0),
        env.DB.prepare('INSERT OR IGNORE INTO daily (day,id) VALUES (?1,?2)').bind(day, id),
      ]);
      return j({ ok: true });
    }
    if (url.pathname === '/stats' || url.pathname === '/dashboard') {
      if (!env.ADMIN_KEY || url.searchParams.get('key') !== env.ADMIN_KEY) return new Response('forbidden', { status: 403 });
      const now = Date.now();
      const one = async (q, ...a) => (await env.DB.prepare(q).bind(...a).first()) || {};
      const all = async (q, ...a) => (await env.DB.prepare(q).bind(...a).all()).results || [];
      const d = {
        online_now: (await one('SELECT COUNT(*) n FROM installs WHERE last_seen>?', now - 10 * 60e3)).n,
        active_24h: (await one('SELECT COUNT(*) n FROM installs WHERE last_seen>?', now - 864e5)).n,
        active_7d: (await one('SELECT COUNT(*) n FROM installs WHERE last_seen>?', now - 7 * 864e5)).n,
        active_30d: (await one('SELECT COUNT(*) n FROM installs WHERE last_seen>?', now - 30 * 864e5)).n,
        total_installs: (await one('SELECT COUNT(*) n FROM installs')).n,
        new_7d: (await one('SELECT COUNT(*) n FROM installs WHERE first_seen>?', now - 7 * 864e5)).n,
        stremio_30d: (await one('SELECT COUNT(*) n FROM installs WHERE stremio=1 AND last_seen>?', now - 30 * 864e5)).n,
        versions: await all('SELECT vn k, COUNT(*) n FROM installs WHERE last_seen>? GROUP BY vn ORDER BY n DESC LIMIT 15', now - 30 * 864e5),
        android: await all('SELECT sdk k, COUNT(*) n FROM installs WHERE last_seen>? GROUP BY sdk ORDER BY n DESC LIMIT 15', now - 30 * 864e5),
        models: await all('SELECT model k, COUNT(*) n FROM installs WHERE last_seen>? GROUP BY model ORDER BY n DESC LIMIT 15', now - 30 * 864e5),
        countries: await all('SELECT country k, COUNT(*) n FROM installs WHERE last_seen>? GROUP BY country ORDER BY n DESC LIMIT 15', now - 30 * 864e5),
        languages: await all('SELECT lang k, COUNT(*) n FROM installs WHERE last_seen>? GROUP BY lang ORDER BY n DESC LIMIT 10', now - 30 * 864e5),
        daily: await all('SELECT day k, COUNT(*) n FROM daily GROUP BY day ORDER BY day DESC LIMIT 30'),
      };
      const svcRows = await all('SELECT svc FROM installs WHERE last_seen>?', now - 30 * 864e5);
      const sc = {}; for (const r of svcRows) for (const s of (r.svc || '').split(',').filter(Boolean)) sc[s] = (sc[s] || 0) + 1;
      d.services = Object.entries(sc).sort((a, b) => b[1] - a[1]).map(([k, n]) => ({ k, n }));
      if (url.pathname === '/stats') return j(d);
      return new Response(page(d), { headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' } });
    }
    return new Response('Jellyarr stats', { status: 404 });
  },
};

function page(d) {
  const esc = s => String(s ?? '-').replace(/[&<>]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]));
  const tbl = (t, rows) => { const m = Math.max(1, ...rows.map(r => r.n)); return `<section><h3>${t}</h3>${rows.map(r => `<div class=r><span>${esc(r.k)}</span><i style="width:${Math.round(r.n / m * 100)}%"></i><b>${r.n}</b></div>`).join('') || '<p>-</p>'}</section>`; };
  const tile = (t, v) => `<div class=t><b>${v ?? 0}</b><span>${t}</span></div>`;
  return `<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><meta http-equiv=refresh content=60>
<title>Jellyarr stats</title><style>
:root{--bg:#fff;--fg:#1a1a1a;--card:#f3f4f6;--ac:#6d5ef5}@media(prefers-color-scheme:dark){:root{--bg:#111;--fg:#eee;--card:#1d1d22}}
body{margin:0;padding:16px;background:var(--bg);color:var(--fg);font:15px system-ui;max-width:900px;margin:auto}
.g{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:10px}.t{background:var(--card);border-radius:12px;padding:14px}.t b{font-size:28px;display:block}.t span{opacity:.7;font-size:13px}
section{background:var(--card);border-radius:12px;padding:12px 14px;margin-top:12px}h3{margin:0 0 8px}
.r{position:relative;display:flex;justify-content:space-between;padding:4px 6px;margin:2px 0}.r i{position:absolute;left:0;top:0;bottom:0;background:var(--ac);opacity:.18;border-radius:6px}.r span,.r b{position:relative}
</style><h2>Jellyarr</h2><div class=g>${tile('متصل الآن (10 د)', d.online_now)}${tile('نشط 24 ساعة', d.active_24h)}${tile('نشط 7 أيام', d.active_7d)}${tile('نشط 30 يوم', d.active_30d)}${tile('إجمالي التثبيتات', d.total_installs)}${tile('جديد (7 أيام)', d.new_7d)}${tile('Stremio (30 يوم)', d.stremio_30d)}</div>
${tbl('النسخ (30 يوم)', d.versions)}${tbl('الخدمات العاملة', d.services)}${tbl('أندرويد (SDK)', d.android)}${tbl('الأجهزة', d.models)}${tbl('الدول', d.countries)}${tbl('اللغات', d.languages)}${tbl('نشطون يوميًا', d.daily)}`;
}
