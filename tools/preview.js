const { chromium } = require('playwright');
const http = require('http'), fs = require('fs'), path = require('path');
const ROOT = process.env.AUREL_WEB || path.join(__dirname, '..', 'target/dx/aurel/debug/web/public');
const OUT = process.argv[2] || path.join(__dirname, '..', 'target/shots');
fs.mkdirSync(OUT, { recursive: true });
const types = { '.html': 'text/html', '.js': 'text/javascript', '.wasm': 'application/wasm', '.css': 'text/css' };
const server = http.createServer((req, res) => {
  let p = decodeURIComponent(req.url.split('?')[0]);
  let f = path.join(ROOT, p === '/' ? 'index.html' : p);
  if (!fs.existsSync(f) || fs.statSync(f).isDirectory()) f = path.join(ROOT, 'index.html');
  res.writeHead(200, { 'content-type': types[path.extname(f)] || 'application/octet-stream' });
  fs.createReadStream(f).pipe(res);
}).listen(0);

const NAMES = ['The Last Voyage','Neon Harbor','Quiet Machines','Midnight Atlas','Paper Kingdoms','Saltwater','Glass Orchard','Iron Meridian','Echo Valley','Blue Hour','Wild Signal','Ember Road','Northern Lights Club','A Very Long Title That Should Be Cut Off Cleanly','Tidewater','Silver Lining','Hollow Crown','Parallel Streets','Low Tide','Daybreak'];
const GEN = ['Action','Drama','Sci-Fi','Comedy','Crime','Animation','Thriller','Adventure'];
const COLORS = [['#0f4c75','#3282b8'],['#6a1b4d','#c9485b'],['#1b4332','#52b788'],['#5a189a','#9d4edd'],['#7f4f24','#dda15e'],['#03045e','#0096c7'],['#3c096c','#ff7b00'],['#22333b','#c6ac8f']];
function metas(kind, n=20, off=0) {
  return NAMES.slice(0, n).map((name, i) => ({ id: 'tt' + (1000000 + i + off + (kind==='series'?500:0)), imdb_id: 'tt' + (1000000 + i + off + (kind==='series'?500:0)), name, releaseInfo: String(2018 + (i % 8)), imdbRating: (6.1 + (i % 9) * 0.4).toFixed(1), genres: [GEN[i % 8], GEN[(i + 3) % 8], 'Mystery'], description: 'A crew of strangers follows a signal across the sea, and finds that the only way home leads through the one place they swore never to return to. Long enough to need a few lines on a phone screen so the clamp is tested.', poster: 'https://images.metahub.space/poster/medium/' + i + kind + '/img', background: 'https://images.metahub.space/background/medium/' + i + kind + '/img' }));
}
function svg(w, h, i, label) {
  const [a, b] = COLORS[i % COLORS.length];
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="${a}"/><stop offset="1" stop-color="${b}"/></linearGradient></defs><rect width="100%" height="100%" fill="url(#g)"/><circle cx="${w*0.7}" cy="${h*0.3}" r="${Math.min(w,h)*0.22}" fill="rgba(255,255,255,0.12)"/><text x="50%" y="55%" fill="white" font-family="sans-serif" font-size="${Math.round(w/9)}" text-anchor="middle">${label}</text></svg>`;
}
const KEY = '0123456789abcdef0123456789abcdef';
const GW = `http://192.168.1.20:7071/${KEY}`;
async function setup(ctx) {
  await ctx.route('https://v3-cinemeta.strem.io/**', r => {
    const u = r.request().url();
    const kind = u.includes('/series/') ? 'series' : 'movie';
    const off = (u.length * 7) % 5;
    r.fulfill({ status: 200, contentType: 'application/json', headers: { 'access-control-allow-origin': '*' }, body: JSON.stringify({ metas: metas(kind, u.includes('search=') ? 6 : 20, off) }) });
  });
  await ctx.route('https://images.metahub.space/**', r => {
    const u = r.request().url(); const m = u.match(/\/(poster|background)\/medium\/(\d+)/);
    const i = m ? +m[2] : 0; const bg = u.includes('background');
    r.fulfill({ status: 200, contentType: 'image/svg+xml', headers: { 'access-control-allow-origin': '*' }, body: svg(bg ? 640 : 300, bg ? 400 : 450, i, NAMES[i % NAMES.length].slice(0, 14)) });
  });
  await ctx.route(GW + '/**', async r => {
    const u = new URL(r.request().url()); const p = u.pathname.slice(KEY.length + 1);
    const J = (o, s = 200) => r.fulfill({ status: s, contentType: 'application/json', headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' }, body: JSON.stringify(o) });
    if (r.request().method() === 'OPTIONS') return r.fulfill({ status: 204, headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*', 'access-control-allow-methods': '*' } });
    if (p === '/ping') return J({ app: 'aurel-server', version: '1.0.4', services: ['radarr', 'sonarr', 'prowlarr', 'transmission', 'jellyfin'] });
    if (p === '/radarr/movie') return J(NAMES.slice(0, 7).map((n, i) => ({ id: i + 1, title: n, year: 2020 + (i % 4), imdbId: 'tt' + (1000000 + i), hasFile: i % 2 === 0, images: [{ coverType: 'poster', remoteUrl: 'https://images.metahub.space/poster/medium/' + i + 'movie/img' }] })));
    if (p === '/sonarr/series') return J(NAMES.slice(3, 9).map((n, i) => ({ id: i + 1, title: n, year: 2019 + i, imdbId: 'tt' + (1000503 + i), statistics: { percentOfEpisodes: [100, 42, 0, 77, 100, 15][i] }, images: [{ coverType: 'poster', remoteUrl: 'https://images.metahub.space/poster/medium/' + (i + 3) + 'series/img' }] })));
    if (p === '/transmission') return J({ result: 'success', arguments: { torrents: [
      { id: 1, name: 'The.Last.Voyage.2021.1080p.WEB-DL.x265-GRP', percentDone: 0.62, rateDownload: 4200000, eta: 780, status: 4, totalSize: 3200000000 },
      { id: 2, name: 'Quiet.Machines.S01E03.720p.HDTV', percentDone: 1, rateDownload: 0, eta: -1, status: 6, totalSize: 900000000 },
      { id: 3, name: 'Midnight.Atlas.2019.2160p.BluRay.REMUX.HDR.Atmos.7.1-A.Very.Long.Release.Name.That.Must.Truncate', percentDone: 0.07, rateDownload: 900000, eta: 7300, status: 4, totalSize: 58000000000 },
      { id: 4, name: 'Paper.Kingdoms.S02.COMPLETE', percentDone: 0.3, rateDownload: 0, eta: -1, status: 0, totalSize: 12000000000 } ] } });
    if (p.startsWith('/sonarr/series/lookup')) return J([{ title: 'x', year: 2018, imdbId: 'tt1000500', seasons: [0,1,2,3,4,5].map(n => ({ seasonNumber: n, monitored: false })) }]);
    if (p.startsWith('/radarr/movie/lookup')) return J([{ title: 'x', year: 2018, imdbId: 'tt1000000', tmdbId: 1 }]);
    if (p.endsWith('/rootfolder')) return J([{ path: '/media' }]);
    if (p.endsWith('/qualityprofile')) return J([{ id: 1 }]);
    if (r.request().method() === 'POST') return J({ id: 99 });
    return J({}, 404);
  });
}
const shot = async (page, name, opts = {}) => { await page.waitForTimeout(opts.wait ?? 500); await page.screenshot({ path: `${OUT}/${name}.png` }); };
const phone = { width: 390, height: 844 };

(async () => {
  const browser = await chromium.launch();
  const base = `http://127.0.0.1:${server.address().port}/`;
  async function run(tag, ctxOpts, steps) {
    const ctx = await browser.newContext({ viewport: phone, deviceScaleFactor: 2, ...ctxOpts });
    await setup(ctx);
    const page = await ctx.newPage();
    page.on('pageerror', e => console.log(`[${tag}] pageerror:`, e.message));
    page.on('console', m => { if (m.type() === 'error') console.log(`[${tag}] console.error:`, m.text().slice(0, 200)); });
    await page.goto(base); await page.waitForSelector('.nav', { timeout: 30000 });
    await steps(page);
    await ctx.close();
  }
  const pair = async page => {
    await page.click('.nav-item:nth-child(5)'); await page.waitForTimeout(300);
    await page.fill('input[type=url]', `aurel://pair?host=192.168.1.20&port=7071&key=${KEY}`);
    await page.click('button[type=submit]'); await page.waitForTimeout(800);
  };
  await run('en-dark', { colorScheme: 'dark', locale: 'en-US' }, async page => {
    await page.waitForSelector('.poster-frame img', { timeout: 20000 });
    await shot(page, '01-discover', { wait: 900 });
    await page.evaluate(() => document.querySelector('.screen').scrollTo(0, 520)); await shot(page, '02-discover-scrolled');
    await page.click('.row .poster >> nth=1'); await shot(page, '03-sheet-movie', { wait: 700 });
    await page.goBack(); await page.waitForTimeout(400);
    await page.fill('.search input', 'voyage'); await page.press('.search input', 'Enter'); await shot(page, '04-search', { wait: 800 });
    await pair(page); await shot(page, '05-server-paired');
    await page.click('.nav-item:nth-child(1)'); await page.waitForTimeout(500);
    await page.click('.seg >> nth=2'); await page.waitForTimeout(600);
    await page.click('.row .poster:not(:has(.badge)) >> nth=0'); await page.waitForTimeout(500);
    await page.click('.btn.primary'); await shot(page, '06-season-picker', { wait: 900 });
    await page.evaluate(() => document.querySelectorAll('.option')[5].click()); await shot(page, '07-season-chips');
    await page.goBack(); await page.waitForTimeout(400);
    await page.click('.nav-item:nth-child(2)'); await shot(page, '08-movies', { wait: 900 });
    await page.click('.nav-item:nth-child(3)'); await shot(page, '09-series', { wait: 900 });
    await page.click('.nav-item:nth-child(4)'); await shot(page, '10-downloads', { wait: 900 });
    await page.click('.top .icon-btn:last-child'); await shot(page, '11-settings', { wait: 600 });
    await page.evaluate(() => document.querySelector('.page').scrollTo(0, 9999)); await shot(page, '12-settings-bottom');
    await page.evaluate(() => document.querySelector('.page').scrollTo(0, 0));
    await page.click('.row-btn >> nth=0'); await shot(page, '13-language', { wait: 500 });
  });
  await run('ar-light', { colorScheme: 'light', locale: 'ar-SA' }, async page => {
    await page.waitForSelector('.poster-frame img', { timeout: 20000 });
    await shot(page, '20-ar-discover', { wait: 900 });
    await page.click('.row .poster >> nth=1'); await shot(page, '21-ar-sheet', { wait: 700 });
  });
  await run('fr-system-light', { colorScheme: 'light', locale: 'fr-FR' }, async page => {
    await page.waitForSelector('.poster-frame img', { timeout: 20000 });
    await shot(page, '30-fr-discover-darkdefault', { wait: 900 });
    await page.click('.top .icon-btn:last-child'); await page.waitForTimeout(300);
    await page.click('.page .seg >> nth=2'); await page.waitForTimeout(300);
    await page.click('.page .swatch >> nth=1'); await shot(page, '31-fr-settings-light-violet', { wait: 500 });
  });
  await browser.close(); server.close();
})().catch(e => { console.error(e); process.exit(1); });
