#!/usr/bin/env python3
"""Render the NOVER website into a folder a web server can serve.

    python3 -I render.py --out DIR --domain novervpn.dk --api https://api.novervpn.dk \
        [--contact kontakt@novervpn.dk] [--owner "Name"] [--downloads DIR]

The pages are plain HTML with three template features:

    <!--include _header.html-->            the named partial, from this folder
    <!--if NAME--> … <!--else NAME--> … <!--end NAME-->
                                           kept or dropped by flag (else is optional)
    {{NAME}}                               a value, HTML-escaped

Flags: contact, owner, windows, android, download (windows or android).
With --downloads, the newest NOVER-Setup-*.exe and *.apk there are copied to
/filer/ and offered on the download page with their size and SHA-256; without
them the page says the apps cannot be downloaded there right now. The home
page links straight to the same files.

Every value is validated, and rendering stops if a placeholder, flag or
include is left over, so a typo cannot reach the live site.
"""

import argparse
import datetime
import hashlib
import html
import pathlib
import re
import shutil
import sys

HERE = pathlib.Path(__file__).resolve().parent
PAGES = ["index.html", "download.html", "faq.html", "privatliv.html", "404.html"]
TEXT = ["robots.txt", "sitemap.xml"]

DOMAIN_RE = re.compile(r"^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
API_RE = re.compile(r"^https://([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}(:[0-9]{1,5})?$")
EMAIL_RE = re.compile(r"^[A-Za-z0-9._%+-]{1,64}@([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
OWNER_RE = re.compile(r"^[^<>{}\"\r\n]{2,120}$")

INCLUDE_RE = re.compile(r"<!--include ([A-Za-z0-9_.-]+)-->\n?")
BLOCK_RE = re.compile(
    r"<!--if ([a-z]+)-->(.*?)(?:<!--else \1-->(.*?))?<!--end \1-->\n?", re.S
)
VAR_RE = re.compile(r"\{\{([A-Z0-9_]+)\}\}")


def fail(msg):
    sys.exit("render.py: " + msg)


def human_size(n):
    mb = n / 1_000_000
    return ("%.1f MB" % mb).replace(".", ",")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def newest(folder, pattern):
    files = [p for p in folder.glob(pattern) if p.is_file()]
    return max(files, key=lambda p: p.stat().st_mtime) if files else None


def render(text, flags, values, name):
    text = INCLUDE_RE.sub(lambda m: (HERE / m.group(1)).read_text(encoding="utf-8"), text)

    def block(m):
        flag, yes, no = m.group(1), m.group(2), m.group(3) or ""
        if flag not in flags:
            fail("%s: unknown flag %r" % (name, flag))
        return yes if flags[flag] else no

    # Blocks do not nest the same flag, but different flags may nest: repeat
    # until nothing changes.
    while True:
        new = BLOCK_RE.sub(block, text)
        if new == text:
            break
        text = new

    def var(m):
        key = m.group(1)
        if key not in values:
            fail("%s: no value for {{%s}}" % (name, key))
        return html.escape(values[key], quote=True)

    text = VAR_RE.sub(var, text)
    for leftover in ("<!--include", "<!--if ", "<!--else ", "<!--end ", "{{"):
        if leftover in text:
            fail("%s: unprocessed %r" % (name, leftover))
    return text


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--out", required=True)
    ap.add_argument("--domain", required=True)
    ap.add_argument("--api", required=True)
    ap.add_argument("--contact", default="")
    ap.add_argument("--owner", default="")
    ap.add_argument("--downloads", default="")
    a = ap.parse_args()

    domain = a.domain.strip().lower()
    api = a.api.strip().rstrip("/").lower()
    contact = a.contact.strip()
    owner = " ".join(a.owner.split())
    if not DOMAIN_RE.match(domain):
        fail("--domain %r is not a domain name" % a.domain)
    if not API_RE.match(api):
        fail("--api %r must be https://host" % a.api)
    if contact and not EMAIL_RE.match(contact):
        fail("--contact %r is not an e-mail address" % a.contact)
    if owner and not OWNER_RE.match(owner):
        fail("--owner %r: 2 to 120 characters, no < > { } or quotes" % a.owner)

    out = pathlib.Path(a.out)
    if out.exists():
        shutil.rmtree(out)
    shutil.copytree(HERE / "assets", out / "assets")

    flags = {"contact": bool(contact), "owner": bool(owner), "windows": False, "android": False}
    values = {
        "DOMAIN": domain,
        "API": api,
        "CONTACT": contact,
        "OWNER": owner,
        "YEAR": str(datetime.date.today().year),
    }

    if a.downloads:
        src = pathlib.Path(a.downloads)
        found = {
            "windows": newest(src, "NOVER-Setup-*.exe") if src.is_dir() else None,
            "android": newest(src, "*.apk") if src.is_dir() else None,
        }
        for key, path in found.items():
            if not path:
                continue
            if not re.match(r"^[A-Za-z0-9._-]{1,100}$", path.name):
                fail("download %r: use only letters, digits, '.', '_' and '-' in the file name" % path.name)
            (out / "filer").mkdir(exist_ok=True)
            shutil.copy2(path, out / "filer" / path.name)
            up = key.upper()
            flags[key] = True
            values[up + "_URL"] = "/filer/" + path.name
            values[up + "_NAME"] = path.name
            values[up + "_SIZE"] = human_size(path.stat().st_size)
            values[up + "_SHA256"] = sha256(path)
    flags["download"] = flags["windows"] or flags["android"]

    for name in PAGES + TEXT:
        text = (HERE / name).read_text(encoding="utf-8")
        (out / name).write_text(render(text, flags, values, name), encoding="utf-8")

    offered = [k for k in ("windows", "android") if flags[k]]
    print("rendered %d pages into %s; downloads: %s" % (len(PAGES), out, ", ".join(offered) or "none"))


if __name__ == "__main__":
    main()
