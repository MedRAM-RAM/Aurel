import json,re,sys,collections
S='/tmp/claude-0/s/912878048652/scratchpad/'
c=json.load(open(S+'cands.json')); inp=json.load(open(S+'dump/in.json')); out=json.load(open(S+'dump/out.json'))
NAMES=set('''Jellyfin Radarr Sonarr Prowlarr Transmission qBittorrent Trakt Stremio Nuvio Aurel Server Player Wi Fi TV MB GB KB TB kB s HTTP HTTPS API RAM CPU GPU FFmpeg GitHub SubDL Android Google Chrome YouTube Xiaomi Vivo Oppo Huawei Samsung MIUI Kodi Swiftfin Infuse VLC PIN QR URL IP LAN VPN DNS UPnP DHT PEX LPD NFO TMDb TVDb TMDB TVDB IMDb IMDB Fanart OMDb x264 x265 HEVC AV1 HDR SDR DV Dolby Vision SRT ASS MKV MP4 AAC AC3 EAC3 DTS Mbps kbps fps px dp ms m h d K p Kp ISO OK Cinemeta Letterboxd MedRAM Ko Kofi Jellyarr Termux Cloudflare FlareSolverr RSS UTC ID UUID SHA JSON XML GPLv3 GPL OFL Readex Pro PROPER REPACK CAM Telesync NVDEC VAAPI MediaCodec H264 H265 VP9 VP8 WebView Fishbowl FishBowl WebUI Web UI Bazarr Lidarr Readarr Discord Telegram BitTorrent uTorrent SSE SQLite XAML Realtek Mediatek Snapdragon Exynos arm64 v8a ARM aarch64 ARM64 Ethernet Simkl MDBList Anime Kitsu AniList MAL'''.split())
def latin(s): return [w for w in re.findall(r"[A-Za-z][A-Za-z']+",s) if w not in NAMES]
def bad(t):
    r=[]
    for v in 'ab':
        o=out[t+'\x01'+v]; i=inp[t+'\x01'+v]
        l=latin(o)
        if l: r.append(o)
    return r
left={}
for t,w in c.items():
    b=bad(t)
    if b: left[t]=(w,b)
if __name__=='__main__':
    print(len(left))
    by=collections.defaultdict(list)
    for t,(w,b) in left.items(): by[w[0].split(':')[0]].append((t,w,b))
    for f in sorted(by): print(f,len(by[f]))
