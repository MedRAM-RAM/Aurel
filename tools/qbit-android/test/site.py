#!/usr/bin/env python3
"""The other side of the emulator test: a small web site with a search plugin, what it finds, and the torrents' files.

site.py make <dir> <host url>   writes the plugins and torrents
site.py serve <dir> <port>      serves them (with byte ranges, which web seeds need)
"""
import hashlib, http.server, json, os, random, re, shutil, sys, urllib.parse


def bencode(x):
    if isinstance(x, int): return b"i%de" % x
    if isinstance(x, str): x = x.encode()
    if isinstance(x, bytes): return b"%d:%s" % (len(x), x)
    if isinstance(x, list): return b"l" + b"".join(map(bencode, x)) + b"e"
    return b"d" + b"".join(bencode(k) + bencode(x[k]) for k in sorted(x)) + b"e"


def torrent(root, name, files, url, piece=1 << 20):
    """files: {path: size}; one file named like the torrent makes a single-file torrent."""
    rnd, digest, pieces, buf = random.Random(name), None, [], b""
    single = list(files) == [name]
    for path, size in files.items():
        full = os.path.join(root, name if single else os.path.join(name, path))
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "wb") as f:
            left = size
            while left:
                block = rnd.randbytes(min(left, piece))
                f.write(block); left -= len(block); buf += block
                while len(buf) >= piece:
                    pieces.append(hashlib.sha1(buf[:piece]).digest()); buf = buf[piece:]
    if buf: pieces.append(hashlib.sha1(buf).digest())
    info = {"name": name, "piece length": piece, "pieces": b"".join(pieces)}
    if single: info["length"] = files[name]
    else: info["files"] = [{"length": s, "path": p.split("/")} for p, s in files.items()]
    with open(os.path.join(root, re.sub(r"\W+", "-", name) + ".torrent"), "wb") as f:
        f.write(bencode({"info": info, "url-list": [url + "/" if not single else url + "/" + urllib.parse.quote(name)]}))


PLUGIN = '''# VERSION: 1.0
# AUTHORS: Aurel Server emulator test
import json
from html.parser import HTMLParser
from helpers import download_file, retrieve_url
from novaprinter import prettyPrinter


class @NAME@:
    url = '@URL@'
    name = '@NAME@'
    supported_categories = {'all': '0', 'movies': '1'}

    def search(self, what, cat='all'):
        for n, hit in enumerate(json.loads(retrieve_url(f'{self.url}/search.json?q={what}&c={cat}'))):
            prettyPrinter({'link': self.url + hit['path'], 'name': hit['name'] + ' ' + what, 'size': hit['size'],
                           'seeds': 10 - n, 'leech': 1, 'engine_url': self.url, 'desc_link': self.url, 'pub_date': 1700000000})
        @EXTRA@

    def download_torrent(self, info):
        print(download_file(info))
'''
# An https page through Python's own TLS and Android's DNS, and its title parsed with the C accelerated modules.
HTTPS = '''page = retrieve_url('https://www.python.org/')
        prettyPrinter({'link': 'magnet:?xt=urn:btih:' + 'a' * 40, 'name': 'https ' + str('</html>' in page), 'size': '1 GB',
                       'seeds': 1, 'leech': 1, 'engine_url': self.url})'''
SLOW = "import time; time.sleep(120)"


def make(root, url):
    shutil.rmtree(root, ignore_errors=True); os.makedirs(root)
    for name, extra in {"aurelone": "pass", "aureltwo": "pass", "aurelhttps": HTTPS, "aurelslow": SLOW}.items():
        with open(f"{root}/{name}.py", "w") as f:
            f.write(PLUGIN.replace("@NAME@", name).replace("@URL@", url).replace("@EXTRA@", extra))
    torrent(root, "big.bin", {"big.bin": 512 << 20}, url)
    torrent(root, "small", {"one.bin": 3 << 20, "folder/two.bin": 2 << 20}, url)
    # Names a phone's own storage takes and an SD card (FAT, exFAT) does not, Arabic, and one as long as it may be.
    torrent(root, "names", {'Who? "You": 1*2|3 <x>.bin': 1 << 20, "فيلم عربي: الجزء 2.mkv": 1 << 20,
                            "trailing dots...": 1 << 20, "ل" * 100 + ".srt": 1 << 20}, url)
    # FAT takes no name that ends with a space. Two files: a web seed is asked for a lone one by the torrent's name.
    torrent(root, "space", {"end space /a.bin": 1 << 20, "b.bin": 1 << 20}, url)
    json.dump([{"name": "small", "path": "/small.torrent", "size": "5 MB"}, {"name": "big", "path": "/big-bin.torrent", "size": "512 MB"}],
              open(f"{root}/search.json", "w"))


class Handler(http.server.SimpleHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def translate_path(self, path):
        """libtorrent asks a web seed for the name it gave the file on the phone, without what FAT refuses: any file with
        the same letters and digits is meant."""
        at = os.getcwd(); plain = lambda name: re.sub(r"[\W_]+", "", name)
        for part in filter(None, urllib.parse.unquote(path.split("?")[0]).split("/")):
            names = os.listdir(at) if os.path.isdir(at) else []
            at = os.path.join(at, part if part in names else next((n for n in names if plain(n) == plain(part)), "?"))
        return at

    def do_GET(self):
        path = self.translate_path(self.path)
        if not os.path.isfile(path): return self.send_error(404)
        size = os.path.getsize(path); start, end, code = 0, size - 1, 200
        if m := re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", "")):
            start, end, code = int(m[1]), min(int(m[2] or size - 1), size - 1), 206
        self.send_response(code)
        if code == 206: self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("Accept-Ranges", "bytes"); self.send_header("Content-Length", str(end - start + 1)); self.end_headers()
        with open(path, "rb") as f:
            f.seek(start); left = end - start + 1
            while left > 0 and (block := f.read(min(left, 1 << 18))):
                self.wfile.write(block); left -= len(block)


if __name__ == "__main__":
    if sys.argv[1] == "make": make(sys.argv[2], sys.argv[3].rstrip("/"))
    else:
        os.chdir(sys.argv[2])
        http.server.ThreadingHTTPServer(("0.0.0.0", int(sys.argv[3])), Handler).serve_forever()
