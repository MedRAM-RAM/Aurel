"""Run on the device by the pack's own python3: every compiled module loads, processes and threads work, https is trusted."""
import glob, importlib, multiprocessing as MP, os, sys, sysconfig, time


def square(x):
    time.sleep(0.02)
    return x * x, os.getpid()


if __name__ == "__main__":
    print(sys.version, sys.executable, "processes:", os.cpu_count())
    bad = []
    native = [os.path.basename(p).split(".")[0] for p in glob.glob(sysconfig.get_path("platstdlib") + "/lib-dynload/*.so")]
    for name in sorted(native) + ["ssl", "sqlite3", "ctypes", "hashlib", "xml.etree.ElementTree", "html.parser", "http.cookiejar",
                                  "urllib.request", "concurrent.futures", "asyncio", "email", "json", "gzip", "zipfile", "uuid",
                                  "multiprocessing.pool", "multiprocessing.shared_memory", "zoneinfo", "logging.handlers"]:
        try: importlib.import_module(name)
        except Exception as e: bad.append(f"{name}: {e!r}")
    print(len(native), "compiled modules, failed:", bad)

    started = time.time()
    with MP.get_context("spawn").Pool(4) as pool: rows = pool.map(square, range(20))
    print("processes:", sum(r[0] for r in rows), "in", len({r[1] for r in rows}), "processes,", round(time.time() - started, 1), "s")
    from multiprocessing.dummy import Pool
    with Pool(8) as pool: threads = sum(pool.map(lambda x: x + 1, range(100)))

    trusted = {}
    if "offline" not in sys.argv:
        import ssl, urllib.request
        for host in ("www.python.org", "github.com", "www.wikipedia.org", "letsencrypt.org"):
            try:
                with urllib.request.urlopen(f"https://{host}/", timeout=20) as r: trusted[host] = r.status
            except OSError as e: trusted[host] = repr(e)
    print("https:", trusted)
    print("left in TMPDIR:", os.listdir(os.environ["TMPDIR"]))
    https = "offline" in sys.argv or (list(trusted.values()).count(200) >= 2 and "CERTIFICATE" not in str(trusted))
    sys.exit(not (not bad and sum(r[0] for r in rows) == 2470 and threads == 5050 and https))
