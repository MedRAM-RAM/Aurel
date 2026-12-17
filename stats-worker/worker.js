// Anonymous usage stats for Aurel Server. Stores no IP address and nothing user specific.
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
            brand,code,mname,dev,rel,patch,cores,ram,disk,dfree,scr,dpi,tv,theme,inst,sess)
          VALUES (?1,?2,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25,?26,?2)
          ON CONFLICT(id) DO UPDATE SET last_seen=?2,vc=?3,vn=?4,sdk=?5,abi=?6,model=?7,lang=?8,country=?9,svc=?10,stremio=?11,
            brand=?12,code=?13,mname=?14,dev=?15,rel=?16,patch=?17,cores=?18,ram=?19,disk=?20,dfree=?21,scr=?22,dpi=?23,tv=?24,theme=?25,inst=?26,
            sess=CASE WHEN ?2 - last_seen > 900000 OR sess IS NULL THEN ?2 ELSE sess END`)
          .bind(id, now, num(b.vc), clip(b.vn, 20), num(b.sdk), clip(b.abi, 20), model, clip(b.lang, 8), clip(req.cf?.country, 4),
            list(b.svc), b.stremio ? 1 : 0,
            clip(b.brand, 30), code, clip(b.mname, 60), clip(b.dev, 40), clip(b.rel, 12), clip(b.patch, 12), num(b.cores),
            num(b.ram), num(b.disk), num(b.dfree), clip(b.scr, 12), num(b.dpi), b.tv ? 1 : 0, clip(b.theme, 12), list(b.inst)),
        env.DB.prepare('INSERT OR IGNORE INTO daily (day,id) VALUES (?1,?2)').bind(day, id),
      ]);
      return j({ ok: true });
    }
    // Messages the app shows once as a dialog. Public (the app reads it); written from the dashboard.
    if (url.pathname === '/announcements.json') {
      const rows = (await env.DB.prepare(`SELECT id, ar_title, ar_body, en_title, en_body, min, max, until, url FROM messages
        WHERE active = 1 AND (until = '' OR until >= strftime('%Y-%m-%d','now')) ORDER BY created ASC LIMIT 20`).all()).results || [];
      const messages = rows.map(r => ({
        id: r.id, min: r.min, max: r.max, until: r.until, url: r.url,
        ar: { title: r.ar_title, body: r.ar_body }, en: { title: r.en_title, body: r.en_body },
      }));
      return new Response(JSON.stringify({ messages }), { headers: { 'content-type': 'application/json; charset=utf-8', 'access-control-allow-origin': '*', 'cache-control': 'public, max-age=60' } });
    }
    // the admin key goes in a header, never in the address (addresses are logged and kept in browser history)
    const sent = (/^Bearer\s+(.+)$/i.exec(req.headers.get('authorization') || '') || [])[1] || req.headers.get('x-admin-key') || '';
    const authed = !!env.ADMIN_KEY && !!sent && sent.trim() === env.ADMIN_KEY;
    if (url.pathname === '/msg' && req.method === 'POST') {
      if (!authed) return j({ ok: false, error: 'forbidden' }, 403);
      let b; try { b = await req.json(); } catch { return j({ ok: false, error: 'json' }, 400); }
      const id = clip(b.id, 60).replace(/[^\w-]/g, '');
      if (b.action === 'delete' && id) { await env.DB.prepare('DELETE FROM messages WHERE id=?1').bind(id).run(); return j({ ok: true }); }
      if (b.action === 'toggle' && id) { await env.DB.prepare('UPDATE messages SET active=?2 WHERE id=?1').bind(id, b.active ? 1 : 0).run(); return j({ ok: true }); }
      if (b.action === 'save') {
        const m = {
          ar_title: clip(b.ar_title, 120).trim(), ar_body: clip(b.ar_body, 1500).trim(),
          en_title: clip(b.en_title, 120).trim(), en_body: clip(b.en_body, 1500).trim(),
          min: num(b.min), max: num(b.max), until: clip(b.until, 10), url: clip(b.url, 300).trim(),
        };
        if (!m.ar_body && !m.en_body) return j({ ok: false, error: 'اكتب نص الرسالة بالعربية أو بالإنجليزية.' }, 400);
        if (m.until && !/^\d{4}-\d{2}-\d{2}$/.test(m.until)) return j({ ok: false, error: 'تاريخ الانتهاء غير صالح.' }, 400);
        if (m.url && !m.url.startsWith('https://')) return j({ ok: false, error: 'الرابط يجب أن يبدأ بـ https://' }, 400);
        if (m.max && m.max < m.min) return j({ ok: false, error: 'أعلى إصدار أقل من أدنى إصدار.' }, 400);
        const mid = id || ('m' + Date.now().toString(36));
        await env.DB.prepare(`INSERT INTO messages (id,ar_title,ar_body,en_title,en_body,min,max,until,url,created,active)
          VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,1)
          ON CONFLICT(id) DO UPDATE SET ar_title=?2,ar_body=?3,en_title=?4,en_body=?5,min=?6,max=?7,until=?8,url=?9,active=1`)
          .bind(mid, m.ar_title, m.ar_body, m.en_title, m.en_body, m.min, m.max, m.until, m.url, Date.now()).run();
        return j({ ok: true, id: mid });
      }
      return j({ ok: false, error: 'action' }, 400);
    }
    if (url.pathname === '/stats' || url.pathname === '/dashboard') {
      if (!authed) return new Response('forbidden', { status: 403 });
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
        recent: await all(`SELECT ${NAME} name, i.code, i.vn, COALESCE(NULLIF(i.rel,''), 'SDK ' || i.sdk) android, i.country, i.ram, i.disk, i.last_seen, i.first_seen, COALESCE(i.sess, i.last_seen) sess ${FROM} WHERE i.last_seen>? ORDER BY COALESCE(i.sess, i.last_seen) ASC LIMIT 30`, now - 10 * 60e3),
      };
      const count = rows => { const c = {}; for (const r of rows) for (const s of (r.v || '').split(',').filter(Boolean)) c[s] = (c[s] || 0) + 1; return Object.entries(c).sort((a, b) => b[1] - a[1]).map(([k, n]) => ({ k, n })); };
      d.services = count(await all('SELECT svc v FROM installs WHERE last_seen>?', m30));
      d.installed = count(await all('SELECT inst v FROM installs WHERE last_seen>? AND inst IS NOT NULL', m30));
      if (url.pathname === '/stats') return j(d);
      d.msgs = (await all('SELECT * FROM messages ORDER BY created DESC LIMIT 50'));
      d.vers = await all('SELECT vc, vn, COUNT(*) n FROM installs WHERE last_seen>? AND vc>0 GROUP BY vc, vn ORDER BY vc DESC', m30);
      d.now = now;
      return new Response(page(d), { headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' } });
    }
    return new Response('Aurel Server stats', { status: 404 });
  },
};

const PANEL_CSS = `
.m-form{display:grid;gap:10px}.m-form label{display:grid;gap:4px;font-size:13px;opacity:.9}
.m-form input,.m-form textarea,.m-form select{font:inherit;color:inherit;background:var(--bg);border:1px solid #8884;border-radius:10px;padding:9px 10px;width:100%;box-sizing:border-box}
.m-form textarea{min-height:76px;resize:vertical}.m-2{display:grid;grid-template-columns:1fr 1fr;gap:10px}@media(max-width:600px){.m-2{grid-template-columns:1fr}}
.m-lang{border:1px solid #8883;border-radius:12px;padding:10px;display:grid;gap:8px}.m-lang b{font-size:13px}
button{font:inherit;border:0;border-radius:10px;padding:10px 16px;cursor:pointer;background:var(--card);color:var(--fg);border:1px solid #8884}
button.go{background:var(--ac);color:#fff;border-color:var(--ac);font-weight:700}button.bad{color:#e5484d}
.m-row{display:flex;gap:8px;flex-wrap:wrap;align-items:center}.m-hint{font-size:12px;opacity:.65}.m-aud{font-weight:700}
.m-item{border:1px solid #8883;border-radius:12px;padding:10px 12px;margin-top:8px}.m-item p{margin:4px 0;white-space:pre-wrap}
.tag{display:inline-block;font-size:11px;border-radius:99px;padding:2px 9px;margin-inline-end:6px;background:#8883}.tag.on{background:#1f9d5533;color:#1f9d55}.tag.off{background:#e5484d22;color:#e5484d}
.pv{margin-top:10px;display:grid;grid-template-columns:1fr 1fr;gap:10px}@media(max-width:600px){.pv{grid-template-columns:1fr}}
.dlg{background:var(--bg);border:1px solid #8885;border-radius:18px;padding:16px;box-shadow:0 8px 24px #0004}.dlg h4{margin:0 0 8px;font-size:17px}.dlg p{margin:0 0 14px;white-space:pre-wrap;opacity:.85}.dlg .bt{display:flex;gap:16px;justify-content:flex-end;font-weight:700;color:var(--ac)}
#msg-status{min-height:20px;font-size:13px}
`;
const PANEL_JS = `
const D = JSON.parse(document.getElementById('md').textContent);
const $ = id => document.getElementById(id);
const key = new URLSearchParams(location.search).get('key');
const esc = s => String(s == null ? '' : s).replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const call = body => fetch('/msg?key=' + encodeURIComponent(key), {method:'POST', headers:{'content-type':'application/json'}, body: JSON.stringify(body)}).then(r => r.json());
const today = new Date(D.now).toISOString().slice(0, 10);
function fill(sel, none, which) {
  sel.innerHTML = '<option value="0">' + none + '</option>' + D.vers.slice().reverse().map(v => '<option value="' + v.vc + '">' + esc(v.vn) + '</option>').join('');
}
fill($('m_min'), 'كل الإصدارات (من الأقدم)'); fill($('m_max'), 'بلا حد (حتى الأحدث)');
function audience() {
  const lo = +$('m_min').value, hi = +$('m_max').value;
  const n = D.vers.filter(v => v.vc >= lo && (!hi || v.vc <= hi)).reduce((a, v) => a + v.n, 0);
  $('m_aud').textContent = n;
}
['m_min', 'm_max'].forEach(i => $(i).addEventListener('change', audience)); audience();
function val() {
  return {ar_title: $('m_ar_t').value, ar_body: $('m_ar_b').value, en_title: $('m_en_t').value, en_body: $('m_en_b').value,
    min: +$('m_min').value, max: +$('m_max').value, until: $('m_until').value, url: $('m_url').value};
}
function dlg(title, body, url, ar) {
  if (!body) return '<div class="dlg"><p>-</p></div>';
  return '<div class="dlg" dir="' + (ar ? 'rtl' : 'ltr') + '">' + (title ? '<h4>' + esc(title) + '</h4>' : '') + '<p>' + esc(body) + '</p><div class="bt">' + (url ? '<span>' + (ar ? 'فتح' : 'Open') + '</span>' : '') + '<span style="opacity:.6">' + (ar ? 'إغلاق' : 'Close') + '</span></div></div>';
}
$('m_prev').onclick = () => { const v = val(); $('m_pv').innerHTML = dlg(v.ar_title, v.ar_body, v.url, true) + dlg(v.en_title, v.en_body, v.url, false); };
function clearForm() { $('m_id').value = ''; ['m_ar_t','m_ar_b','m_en_t','m_en_b','m_url','m_until'].forEach(i => $(i).value = ''); $('m_min').value = '0'; $('m_max').value = '0'; $('m_pv').innerHTML = ''; $('m_head').textContent = 'رسالة جديدة'; $('m_new').checked = true; $('m_newrow').style.display = 'none'; audience(); }
$('m_clear').onclick = clearForm;
$('m_send').onclick = async () => {
  const v = val();
  if (!v.ar_body.trim() && !v.en_body.trim()) { $('msg-status').textContent = 'اكتب نص الرسالة أولًا.'; return; }
  if (!confirm('ستصل هذه الرسالة إلى نحو ' + $('m_aud').textContent + ' جهاز عند فتحهم التطبيق. إرسال؟')) return;
  v.action = 'save'; v.id = $('m_new').checked ? '' : $('m_id').value;
  const r = await call(v);
  $('msg-status').textContent = r.ok ? 'تم الإرسال.' : (r.error || 'تعذر الإرسال.');
  if (r.ok) setTimeout(() => location.reload(), 600);
};
D.msgs.forEach(m => {
  const dead = m.until && m.until < today, on = m.active && !dead;
  const el = document.createElement('div'); el.className = 'm-item';
  el.innerHTML = '<div class="m-row"><span class="tag ' + (on ? 'on' : 'off') + '">' + (on ? 'فعّالة' : dead ? 'منتهية' : 'متوقفة') + '</span><span class="m-hint" dir="ltr">' + esc(m.id) + (m.until ? ' · حتى ' + esc(m.until) : '') + ' · إصدار ' + (m.min || 'أي') + '–' + (m.max || 'أي') + '</span></div>'
    + (m.ar_body ? '<p dir="rtl"><b>' + esc(m.ar_title) + '</b>\\n' + esc(m.ar_body) + '</p>' : '') + (m.en_body ? '<p dir="ltr"><b>' + esc(m.en_title) + '</b>\\n' + esc(m.en_body) + '</p>' : '')
    + '<div class="m-row"><button data-a="edit">تعديل</button><button data-a="toggle">' + (m.active ? 'إيقاف' : 'تفعيل') + '</button><button class="bad" data-a="del">حذف</button></div>';
  el.querySelector('[data-a=edit]').onclick = () => {
    $('m_id').value = m.id; $('m_ar_t').value = m.ar_title; $('m_ar_b').value = m.ar_body; $('m_en_t').value = m.en_title; $('m_en_b').value = m.en_body;
    $('m_url').value = m.url; $('m_until').value = m.until; $('m_min').value = String(m.min); $('m_max').value = String(m.max);
    $('m_head').textContent = 'تعديل: ' + m.id; $('m_new').checked = false; $('m_newrow').style.display = ''; audience(); scrollTo({top: $('m_form').offsetTop - 12, behavior: 'smooth'});
  };
  el.querySelector('[data-a=toggle]').onclick = async () => { await call({action: 'toggle', id: m.id, active: !m.active}); location.reload(); };
  el.querySelector('[data-a=del]').onclick = async () => { if (confirm('حذف هذه الرسالة نهائيًا؟')) { await call({action: 'delete', id: m.id}); location.reload(); } };
  $('m_list').appendChild(el);
});
if (!D.msgs.length) $('m_list').innerHTML = '<p class="m-hint">لا رسائل بعد.</p>';
`;

function messagesPanel(d) {
  const data = JSON.stringify({ msgs: d.msgs, vers: d.vers, now: d.now }).replace(/</g, '\\u003c');
  return `<section id=m_form><h3 id=m_head>رسالة جديدة</h3><div class=m-form>
<input type=hidden id=m_id>
<div class=m-2>
 <div class=m-lang dir=rtl><b>العربية</b><label>العنوان<input id=m_ar_t maxlength=120></label><label>النص<textarea id=m_ar_b maxlength=1500></textarea></label></div>
 <div class=m-lang dir=ltr><b>English</b><label>Title<input id=m_en_t maxlength=120></label><label>Text<textarea id=m_en_b maxlength=1500></textarea></label></div>
</div>
<div class=m-hint>تظهر نص لغة جهاز المستخدم، وإن غابت تظهر اللغة الأخرى.</div>
<div class=m-2>
 <label>من إصدار<select id=m_min></select></label>
 <label>حتى إصدار<select id=m_max></select></label>
</div>
<div class=m-2>
 <label>آخر يوم للعرض (اختياري)<input type=date id=m_until></label>
 <label>رابط يفتحه زر «فتح» (اختياري، https)<input id=m_url dir=ltr placeholder="https://" maxlength=300></label>
</div>
<div class=m-hint>تصل الرسالة إلى نحو <span class=m-aud id=m_aud>0</span> جهاز نشط خلال 30 يومًا. تعمل فقط مع التطبيقات التي تدعم الرسائل (4.73.0 فأحدث).</div>
<label id=m_newrow style="display:none;grid-auto-flow:column;justify-content:start;align-items:center;gap:8px"><input type=checkbox id=m_new checked style="width:auto"> أرسلها كرسالة جديدة (تظهر حتى لمن رأى النسخة السابقة)</label>
<div class=m-row><button class=go id=m_send>إرسال</button><button id=m_prev>معاينة</button><button id=m_clear>مسح</button><span id=msg-status></span></div>
<div class=pv id=m_pv></div>
</div></section>
<section><h3>الرسائل المرسلة</h3><div id=m_list></div></section>
<script type=application/json id=md>${data}</script><script>${PANEL_JS}</script>`;
}

function page(d) {
  const esc = s => String(s ?? '-').replace(/[&<>]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]));
  const tbl = (t, rows) => { const m = Math.max(1, ...rows.map(r => r.n)); return `<section><h3>${t}</h3>${rows.map(r => `<div class=r><span>${esc(r.k)}${r.c && r.c !== r.k ? ` <small dir=ltr>${esc(r.c)}</small>` : ''}</span><i style="width:${Math.round(r.n / m * 100)}%"></i><b>${r.n}</b></div>`).join('') || '<p>-</p>'}</section>`; };
  const tile = (t, v) => `<div class=t><b>${v ?? 0}</b><span>${t}</span></div>`;
  const gb = mb => mb > 0 ? Math.round(mb / 1024) + ' GB' : '-';
  const dur = ms => { const m = Math.max(0, Math.round(ms / 60e3)); if (m < 60) return m + ' د'; const h = Math.floor(m / 60); if (h < 48) return h + ' س ' + (m % 60) + ' د'; return Math.floor(h / 24) + ' يوم'; };
  const now = Date.now();
  const recent = `<section><h3>متصلون الآن (${d.recent.length})</h3>${d.recent.map(r => `<div class=r><span>${esc(r.name)} <small dir=ltr>${esc(r.code)}</small></span><b>متصل منذ ${dur(now - r.sess)} · يستخدم التطبيق منذ ${dur(now - r.first_seen)} · <span dir=ltr>${esc(r.vn)} · Android ${esc(r.android)} · ${esc(r.country || '-')}</span></b></div>`).join('') || '<p>-</p>'}</section>`;
  return `<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
<title>Aurel Server stats</title><style>
:root{--bg:#fff;--fg:#1a1a1a;--card:#f3f4f6;--ac:#6d5ef5}@media(prefers-color-scheme:dark){:root{--bg:#111;--fg:#eee;--card:#1d1d22}}
body{margin:0;padding:16px;background:var(--bg);color:var(--fg);font:15px system-ui;max-width:900px;margin:auto}
.g{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:10px}.t{background:var(--card);border-radius:12px;padding:14px}.t b{font-size:28px;display:block}.t span{opacity:.7;font-size:13px}
section{background:var(--card);border-radius:12px;padding:12px 14px;margin-top:12px}h3{margin:0 0 8px}small{opacity:.55;font-size:12px;margin-inline-start:4px}
.r{position:relative;display:flex;justify-content:space-between;gap:10px;padding:4px 6px;margin:2px 0}.r i{position:absolute;left:0;top:0;bottom:0;background:var(--ac);opacity:.18;border-radius:6px}.r span,.r b{position:relative}.r b{font-weight:600;font-size:13px;text-align:end}
${PANEL_CSS}</style><h2>Aurel Server</h2><div class=g>${tile('متصل الآن (10 د)', d.online_now)}${tile('نشط 24 ساعة', d.active_24h)}${tile('نشط 7 أيام', d.active_7d)}${tile('نشط 30 يوم', d.active_30d)}${tile('إجمالي التثبيتات', d.total_installs)}${tile('جديد (7 أيام)', d.new_7d)}${tile('Stremio (30 يوم)', d.stremio_30d)}</div>
${messagesPanel(d)}${recent}${tbl('الهواتف (30 يوم)', d.models)}${tbl('الشركات', d.brands)}${tbl('النسخ (30 يوم)', d.versions)}${tbl('أندرويد', d.android)}${tbl('معمارية المعالج', d.abis)}${tbl('أنوية المعالج', d.cores)}${tbl('الذاكرة (RAM)', d.ram)}${tbl('مساحة التخزين', d.storage)}${tbl('المساحة الحرة', d.free_space)}${tbl('الشاشات', d.screens)}${tbl('نوع الجهاز', d.form)}${tbl('الخدمات العاملة', d.services)}${tbl('الخدمات المثبتة', d.installed)}${tbl('المظهر', d.themes)}${tbl('الدول', d.countries)}${tbl('اللغات', d.languages)}${tbl('نشطون يوميًا', d.daily)}`;
}
