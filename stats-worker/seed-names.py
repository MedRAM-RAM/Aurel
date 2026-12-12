#!/usr/bin/env python3
"""Builds device_names (model code -> marketing name) from Google's public supported_devices.csv.

  python3 seed-names.py out.sql      # then:  npx wrangler d1 execute jellyarr-stats --remote --file=out.sql
Only phones and tablets sold with a real marketing name are kept; a code that several rows share keeps the first.
"""
import csv, io, sys, urllib.request

URL = "https://storage.googleapis.com/play_public/supported_devices.csv"
SUB = ("redmi", "poco", "mi ", "rog ", "black shark", "galaxy", "pixel", "nexus", "xperia", "moto", "iqoo", "reno", "find ", "nord", "realme", "honor", "magic", "nova", "mate", "nothing")

def label(brand, name):
    b = brand.strip()
    n = name.strip()
    if not n or n.lower() == b.lower():
        return ""
    if n.lower().startswith(b.lower()):
        return n
    if n.lower().startswith(SUB[:4]) and b.lower() == "xiaomi":
        return n
    return (b[:1].upper() + b[1:] if b.islower() else b) + " " + n

def main(out):
    raw = urllib.request.urlopen(URL, timeout=120).read().decode("utf-16")
    rows, seen = [], set()
    for r in csv.DictReader(io.StringIO(raw)):
        model = (r.get("Model") or "").strip()
        name = label(r.get("Retail Branding") or "", r.get("Marketing Name") or "")
        key = model.lower()
        if not model or not name or key in seen or name.lower() == key or name.lower().endswith(" " + key):
            continue
        seen.add(key)
        rows.append((key, name.replace("'", "''")))
    with open(out, "w", encoding="utf-8") as f:
        f.write("DELETE FROM device_names;\n")
        for i in range(0, len(rows), 400):
            vals = ",".join("('%s','%s')" % (k.replace("'", "''"), n) for k, n in rows[i:i + 400])
            f.write("INSERT OR REPLACE INTO device_names (model,name) VALUES %s;\n" % vals)
    print(len(rows), "models")

if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "device_names.sql")
