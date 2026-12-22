#!/usr/bin/env python3
"""Checks the sitemap, the 404 page, the structured data, the pictures and the Google Play link of
the project site (spec W1d, W1e, W6, W7, W8).

Run from the repository root: python3 -I .github/site/check_site.py

The sitemap:
- lists every page under site/ that search engines may index, and nothing else: a page whose
  robots meta says noindex (the 404 page, the legal notice) must not be in it, and the legal
  notice in both languages must say noindex;
- gives each URL the same language alternates (hreflang, x-default included) as the <link
  rel="alternate"> tags in the page itself;
- gives each URL a lastmod (YYYY-MM-DD) that is not later than the last commit that changed the
  page (git log -1 --format=%cs). In a pull request (HEAD is GitHub's merge commit with two
  parents) the lastmod of every page the pull request changes must also be at least the date of
  the last commit of the pull request that changed it: a page cannot change without its lastmod.
  Both together keep lastmod right after a squash merge too, whose commit is never older than
  the commits of the pull request. Needs the full history (checkout with fetch-depth: 0).

The 404 page: GitHub Pages serves it for any missing path, so its links are absolute
(/NapReceiver/...). It must say noindex, and every such link must lead to a file in site/. Link
checkers that resolve relative links do not understand these, so this script checks them.

Active content: no page has an <iframe>, an on...= event attribute or a javascript: URL.

Structured data (JSON-LD, W1e): the only <script> allowed anywhere is a data block
<script type="application/ld+json">. Each one parses as JSON and uses the schema.org context.
Every name, headline, text and description in it is found word for word in the text of the page
body (tags removed; the script cannot tell whether CSS hides an element, so keep such text out of
hidden elements by review). Every url leads to a page of the site and, with a #fragment, to an id
that exists there; the url of the top-level object is the page's canonical. In a FAQPage the
questions are the page's question headings (h2 ending in "?"), the same ones in the same order,
each with the paragraph right after its heading as the answer. The one url outside the site that
JSON-LD may name is the store entry on Google Play (the url of "offers").

Google Play (W8): the store entry https://play.google.com/store/apps/details?id=<applicationId>
is the one store address the site may link to; its id is the applicationId in
app/build.gradle.kts, without any further parameters. Every link to play.google.com (or market:)
is exactly that address; no link leads to another app store or to an app file (.apk, .aab). The
start pages and the guides of both languages show Google's badge in their language, as the link
to the store entry, with its alt text; the badge files are Google's files unchanged (SHA-256), and
their width and height keep the file's proportions and a badge at least 28 px high. Every page
that names Google Play carries Google's trademark line for it in its footer, and every page that
names Android the line for Android. The start pages carry "offers"
in their JSON-LD with the store address, the same on both languages, and the price is visible
on the page.

Pictures (W7): every SVG under site/ is well-formed XML with a <title> (except icon.svg, the copy
of the app icon that the store check compares with docs/design/app-icon.svg), has no <script>, no
<foreignObject> or <image>, no event attribute, no reference outside itself (href only to #id,
url() only to #id, also in a <style>, which pictograms use to follow the colour scheme; no
@import or @font-face) and no <text> other than numerals. A <symbol> with the id of a
glyph in docs/design/glyphs.svg is that glyph unchanged. Budgets: an SVG under site/img/ at most
SVG_BUDGET bytes, a PNG or JPEG there at most RASTER_BUDGET, the pictures one page shows at most
PAGE_BUDGET together (Google's badge not counted, W8). Every <img> of a page leads to a file and
has width, height and alt (alt="" for a decorative one). The app pictures must be the scaled-down copies of the store screenshots
(app_pictures.py check). The og:image of a page is a file of the site, with og:image:alt and with
og:image:width and :height as the file has them; a link preview picture in site/ at most
PREVIEW_BUDGET.
"""

import hashlib
import html
import json
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

sys.dont_write_bytecode = True  # imports from .github/ leave no __pycache__ behind
sys.path.insert(0, str(Path(__file__).resolve().parent))
import app_pictures  # noqa: E402
from check_images import Picture  # noqa: E402  (app_pictures put .github/store on the path)

BASE = "https://sanieldous.github.io/NapReceiver/"
PREFIX = "/NapReceiver/"
NS = {"s": "http://www.sitemaps.org/schemas/sitemap/0.9", "x": "http://www.w3.org/1999/xhtml"}
DATE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
ALTERNATE = re.compile(r"<link\s+rel=\"alternate\"\s+hreflang=\"([^\"]+)\"\s+href=\"([^\"]+)\"\s*>")
LINK = re.compile(r"\b(?:href|src)=\"([^\"]*)\"")
NOINDEX = re.compile(r"<meta\s+name=\"robots\"\s+content=\"[^\"]*\bnoindex\b[^\"]*\"\s*/?>", re.IGNORECASE)
MUST_NOINDEX = ("legal-notice.html", "de/impressum.html")
# The file Google Search Console asks for to prove who owns the site (spec W1d). It is one line of
# text with the ending .html, not a page: no sitemap entry, no page checks.
VERIFICATION = re.compile(r"^google[0-9a-f]+\.html$")


def html_pages(site):
    """Every page of the site: all .html files but the proof files for Google Search Console."""
    return [p for p in sorted(site.rglob("*.html")) if not (p.parent == site and VERIFICATION.match(p.name))]


def check_verification_files(site, errors):
    for p in sorted(site.glob("google*.html")):
        if not VERIFICATION.match(p.name):
            continue
        expected = f"google-site-verification: {p.name}"
        if p.read_text(encoding="utf-8").strip() != expected:
            errors.append(f"{p}: a proof file for Google Search Console holds exactly the line '{expected}'")
ACTIVE = [
    (re.compile(r"<iframe\b", re.IGNORECASE), "an <iframe>"),
    (re.compile(r"<[a-zA-Z][^>]*\son[a-z]+\s*=", re.IGNORECASE), "an on...= event attribute"),
    (re.compile(r"javascript:", re.IGNORECASE), "a javascript: URL"),
]
CANONICAL = re.compile(r"<link rel=\"canonical\" href=\"([^\"]+)\">")
QUESTION = re.compile(r"<h2\b[^>]*>([^<]*\?)</h2>\s*<p>(.*?)</p>", re.DOTALL)
SCRIPT_TAG = re.compile(r"<script\b[^>]*>", re.IGNORECASE)
JSON_LD = re.compile(r"<script type=\"application/ld\+json\">(.*?)</script>", re.DOTALL)
SCRIPT_BLOCK = re.compile(r"<script\b.*?</script>", re.DOTALL | re.IGNORECASE)
VISIBLE_KEYS = {"name", "headline", "text", "description"}
SVG_BUDGET = 8 * 1024
RASTER_BUDGET = 100 * 1024
PAGE_BUDGET = 200 * 1024
PREVIEW_BUDGET = 150 * 1024
OG_META = re.compile(r'<meta property="og:image(|:width|:height|:alt)" content="([^"]*)">')
GLYPHS = Path("docs/design/glyphs.svg")
SVG_NS = "{http://www.w3.org/2000/svg}"
IMG = re.compile(r"<img\b[^>]*>", re.IGNORECASE)
ATTR = re.compile(r"([a-zA-Z-]+)=\"([^\"]*)\"")
SYMBOL = re.compile(r"<symbol id=\"([^\"]+)\".*?</symbol>", re.DOTALL)
NUMERALS = re.compile(r"^[0-9\s]*$")

# Google Play (W8, issue #227).
GRADLE = Path("app/build.gradle.kts")
APPLICATION_ID = re.compile(r'^\s*applicationId\s*=\s*"([^"]+)"', re.MULTILINE)
STORE_PREFIX = "https://play.google.com/store/apps/details?id="
STORE_URL = STORE_PREFIX + "io.github.sanieldous.napreceiver"
HREF = re.compile(r"\bhref=\"([^\"]*)\"")
PLAY_LINK = re.compile(r"^(?:https?://play\.google\.com\b|market:)", re.IGNORECASE)
# Other app stores and app files: the site offers the app only on Google Play (W1, 12.3).
OTHER_STORE = re.compile(
    r"^(?:https?://)?(?:[a-z0-9-]+\.)*(?:f-droid\.org|apkpure\.[a-z]+|apkmirror\.com|aptoide\.com"
    r"|uptodown\.com|appgallery\.huawei\.com|galaxystore\.samsung\.com|galaxy\.store|amazon\.[a-z.]+/[^\"]*appstore"
    r"|apps\.apple\.com)\b", re.IGNORECASE)
APP_FILE = re.compile(r"\.(?:apk|aab|xapk|apks)(?:[?#].*)?$", re.IGNORECASE)
LINKED_IMG = re.compile(r"<a\b([^>]*)>\s*(<img\b[^>]*>)\s*</a>", re.IGNORECASE)
FOOTER = re.compile(r"<footer\b.*?</footer>", re.DOTALL | re.IGNORECASE)
TRADEMARK = "Google Play and the Google Play logo are trademarks of Google LLC."
ANDROID_TRADEMARK = "Android is a trademark of Google LLC."
# Google's trademark lines: a page that names the mark carries the line in its footer (W8).
TRADEMARKS = (("Google Play", TRADEMARK), ("Android", ANDROID_TRADEMARK))
BADGE_NAME = "google-play-badge.png"


class Badge:
    """One of Google's badge files: its alt text, its fingerprint, and where the badge sits in it."""

    def __init__(self, alt, sha256, badge_rows):
        self.alt, self.sha256, self.badge_rows = alt, sha256, badge_rows


# Downloaded unchanged on 22 Dec 2026 from Google's badge files,
# https://play.google.com/intl/en_us/badges/static/images/badges/<en, de>_badge_web_generic.png
# (646 x 250 each). badge_rows: the height of the badge itself in the file, without the
# transparent edge (English 168 of 250, German 192 of 250).
BADGES = {
    "en": Badge("Get it on Google Play", "f72611e2df8e88204009fd896d05d5e8e83c77009c63943bbffa169559934849", 168),
    "de": Badge("Jetzt bei Google Play", "6760aac0db8d24da21f4fd803a06c6ef26c8849e0bd623420973a5666fd3a4c4", 192),
}
MIN_BADGE_HEIGHT = 28  # Google: "The badge height must be a minimum of 28px."
# The pages that show the badge, with their language: the start pages and the guides.
BADGE_PAGES = {
    "index.html": "en",
    "de/index.html": "de",
    "build-your-own-baby-monitor.html": "en",
    "de/babyphone-selbst-zusammenstellen.html": "de",
}
START_PAGES = ("index.html", "de/index.html")


def page_file(url, site):
    """The file under site/ for a URL of the site; a folder means its index.html."""
    if not url.startswith(BASE):
        raise ValueError(f"{url}: not under {BASE}")
    rel = url[len(BASE):]
    if rel == "" or rel.endswith("/"):
        rel += "index.html"
    return site / rel


def git(*args):
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout.strip()


def last_change(path, rev_range=None):
    """Date (YYYY-MM-DD) of the last commit that changed the file, optionally within a range."""
    return git("log", "-1", "--format=%cs", *([rev_range] if rev_range else []), "--", str(path))


def pull_request_range():
    """In GitHub's merge commit of a pull request: the range of the pull request's commits."""
    parents = git("rev-list", "--parents", "-n", "1", "HEAD").split()[1:]
    return "HEAD^1..HEAD^2" if len(parents) == 2 else None


def check_sitemap(site, errors):
    root = ET.parse(site / "sitemap.xml").getroot()
    listed = set()
    pr_range = pull_request_range()
    changed = set(git("diff", "--name-only", "HEAD^1", "HEAD").splitlines()) if pr_range else set()
    for url in root.findall("s:url", NS):
        loc = url.findtext("s:loc", namespaces=NS)
        try:
            path = page_file(loc, site)
        except ValueError as e:
            errors.append(str(e))
            continue
        listed.add(path)
        if not path.is_file():
            errors.append(f"{loc}: no file {path}")
            continue
        if NOINDEX.search(path.read_text(encoding="utf-8")):
            errors.append(f"{loc}: the page says noindex, so it does not belong in the sitemap")

        in_sitemap = {a.get("hreflang"): a.get("href") for a in url.findall("x:link", NS)}
        in_page = dict(ALTERNATE.findall(path.read_text(encoding="utf-8")))
        if in_sitemap != in_page:
            errors.append(f"{loc}: alternates in the sitemap {in_sitemap} differ from the page {in_page}")

        lastmod = url.findtext("s:lastmod", namespaces=NS)
        if not lastmod or not DATE.match(lastmod):
            errors.append(f"{loc}: lastmod must be a date YYYY-MM-DD, not {lastmod!r}")
            continue
        changed_on = last_change(path)
        if not changed_on:
            errors.append(f"{loc}: {path} has no commit; is the history complete (fetch-depth: 0)?")
        elif lastmod > changed_on:
            errors.append(f"{loc}: lastmod {lastmod} is later than the last change of {path} ({changed_on})")
        if pr_range and path.as_posix() in changed:
            changed_in_pr = last_change(path, pr_range)
            if changed_in_pr and lastmod < changed_in_pr:
                errors.append(f"{loc}: this pull request changes {path} (last on {changed_in_pr});"
                              f" set its lastmod in site/sitemap.xml to {changed_in_pr}")

    pages = {p for p in html_pages(site) if not NOINDEX.search(p.read_text(encoding="utf-8"))}
    for p in sorted(pages - listed):
        errors.append(f"{p}: page missing in the sitemap")
    for name in MUST_NOINDEX:
        if (site / name) in pages:
            errors.append(f"{site / name}: the legal notice must say noindex (W2)")


def check_404(site, errors):
    page = site / "404.html"
    text = page.read_text(encoding="utf-8")
    if not NOINDEX.search(text):
        errors.append(f"{page}: needs <meta name=\"robots\" content=\"noindex\">")
    for link in LINK.findall(text):
        if link.startswith(("https://", "#")):
            continue
        if not link.startswith(PREFIX):
            errors.append(f"{page}: link {link} must be absolute ({PREFIX}...), the page is served for any path")
            continue
        target = page_file(BASE + link[len(PREFIX):].split("#")[0], site)
        if not target.is_file():
            errors.append(f"{page}: link {link} leads to no file ({target})")


def visible_text(page_html):
    """The text a reader sees in the body: no tags, no scripts, entities resolved, spaces collapsed."""
    body = page_html.split("<body", 1)[-1]
    body = SCRIPT_BLOCK.sub(" ", body)
    body = re.sub(r"<!--.*?-->", " ", body, flags=re.DOTALL)
    body = re.sub(r"<[^>]+>", "", body)
    return " ".join(html.unescape(body).split())


def plain(fragment):
    """Text of an HTML fragment, as visible_text makes it."""
    return " ".join(html.unescape(re.sub(r"<[^>]+>", "", fragment)).split())


def walk(value, key=None):
    """All (key, string) pairs in a JSON value, at any depth."""
    if isinstance(value, dict):
        for k, v in value.items():
            yield from walk(v, k)
    elif isinstance(value, list):
        for v in value:
            yield from walk(v, key)
    elif isinstance(value, str):
        yield key, value


def check_structured_data(site, errors):
    for page in html_pages(site):
        text = page.read_text(encoding="utf-8")
        for pattern, what in ACTIVE:
            if pattern.search(text):
                errors.append(f"{page}: {what} is not allowed")
        canonical = CANONICAL.search(text)
        for tag in SCRIPT_TAG.findall(text):
            if tag != '<script type="application/ld+json">':
                errors.append(f"{page}: {tag} is not allowed; the only script is a JSON-LD data block")
        visible = None
        for block in JSON_LD.findall(text):
            try:
                data = json.loads(block)
            except json.JSONDecodeError as e:
                errors.append(f"{page}: JSON-LD does not parse: {e}")
                continue
            if not isinstance(data, dict) or data.get("@context") != "https://schema.org":
                errors.append(f"{page}: JSON-LD must be one object with \"@context\": \"https://schema.org\"")
                continue
            if visible is None:
                visible = visible_text(text)
            if not canonical or data.get("url") != canonical.group(1):
                errors.append(f"{page}: the url of the JSON-LD object must be the page's canonical")
            if data.get("@type") == "FAQPage":
                on_page = [(plain(q), plain(a)) for q, a in QUESTION.findall(text)]
                in_data = [(q.get("name"), q.get("acceptedAnswer", {}).get("text"))
                           for q in data.get("mainEntity", [])]
                if on_page != in_data:
                    errors.append(f"{page}: the FAQPage questions and answers differ from the question"
                                  f" headings on the page and the paragraphs after them")
            for key, value in walk(data):
                if key in VISIBLE_KEYS and " ".join(value.split()) not in visible:
                    errors.append(f"{page}: JSON-LD {key} is not visible on the page: {value!r}")
                elif key == "url" and value == STORE_URL:
                    continue  # the store entry, the one url outside the site (W8)
                elif key == "url":
                    try:
                        target = page_file(value.split("#")[0], site)
                    except ValueError as e:
                        errors.append(f"{page}: JSON-LD url {e}")
                        continue
                    if not target.is_file():
                        errors.append(f"{page}: JSON-LD url {value} leads to no file ({target})")
                    elif "#" in value:
                        anchor = value.split("#", 1)[1]
                        if f'id="{anchor}"' not in target.read_text(encoding="utf-8"):
                            errors.append(f"{page}: JSON-LD url {value} leads to no id {anchor!r}")


def check_svg(path, glyphs, errors):
    text = path.read_text(encoding="utf-8")
    try:
        root = ET.fromstring(text)
    except ET.ParseError as e:
        errors.append(f"{path}: not well-formed XML: {e}")
        return
    if root.tag != SVG_NS + "svg":
        errors.append(f"{path}: the root element must be <svg> in the SVG namespace")
    if path.name != "icon.svg" and root.find(SVG_NS + "title") is None:
        errors.append(f"{path}: needs a <title> as a child of <svg>")
    for el in root.iter():
        tag = el.tag.split("}")[-1]
        if tag in ("script", "foreignObject", "image"):
            errors.append(f"{path}: <{tag}> is not allowed")
        if tag in ("text", "tspan") and not NUMERALS.match("".join(el.itertext())):
            errors.append(f"{path}: <{tag}> may hold numerals only; words belong in the HTML")
        for name, value in el.attrib.items():
            local = name.split("}")[-1]
            if local.startswith("on"):
                errors.append(f"{path}: event attribute {local} is not allowed")
            if local == "href" and not value.startswith("#"):
                errors.append(f"{path}: href {value!r} leads outside the file")
            for ref in re.findall(r"url\(([^)]*)\)", value):
                if not ref.strip("'\" ").startswith("#"):
                    errors.append(f"{path}: url({ref}) leads outside the file")
    if re.search(r"@import|@font-face", text):
        errors.append(f"{path}: no @import or @font-face")
    for style in root.iter(SVG_NS + "style"):
        for ref in re.findall(r"url\(([^)]*)\)", style.text or ""):
            if not ref.strip("'\" ").startswith("#"):
                errors.append(f"{path}: url({ref}) in <style> leads outside the file")
    for sid, block in ((m.group(1), m.group(0)) for m in SYMBOL.finditer(text)):
        if sid in glyphs and block != glyphs[sid]:
            errors.append(f"{path}: <symbol id=\"{sid}\"> differs from the glyph in {GLYPHS}; copy it unchanged")


def check_pictures(site, errors):
    glyphs = {m.group(1): m.group(0) for m in SYMBOL.finditer(GLYPHS.read_text(encoding="utf-8"))}
    for svg in sorted(site.rglob("*.svg")):
        check_svg(svg, glyphs, errors)
    for picture in sorted((site / "img").rglob("*")):
        if not picture.is_file():
            continue
        size = picture.stat().st_size
        budget = SVG_BUDGET if picture.suffix == ".svg" else RASTER_BUDGET
        if size > budget:
            errors.append(f"{picture}: {size} bytes, more than the budget of {budget}")
    for page in html_pages(site):
        total, seen = 0, set()
        for tag in IMG.findall(page.read_text(encoding="utf-8")):
            attrs = dict(ATTR.findall(tag))
            for name in ("src", "width", "height", "alt"):
                if name not in attrs:
                    errors.append(f"{page}: {tag} needs {name}")
            src = attrs.get("src", "")
            if src.startswith(PREFIX):
                target = site / src[len(PREFIX):]
            else:
                target = page.parent / src
            if not target.is_file():
                errors.append(f"{page}: picture {src} leads to no file")
                continue
            # Google's badge (W8) does not count: it is Google's file, which the site may not make
            # smaller; it still has the budget of a single picture.
            if target.resolve() not in seen and target.name != BADGE_NAME:
                seen.add(target.resolve())
                total += target.stat().st_size
        if total > PAGE_BUDGET:
            errors.append(f"{page}: its pictures have {total} bytes together, more than {PAGE_BUDGET}")
    for page in html_pages(site):
        meta = dict(OG_META.findall(page.read_text(encoding="utf-8")))
        if "" not in meta:
            continue
        url = meta[""]
        if not url.startswith(BASE):
            errors.append(f"{page}: og:image {url} is not a picture of the site")
            continue
        target = site / url[len(BASE):]
        if not target.is_file():
            errors.append(f"{page}: og:image {url} leads to no file")
            continue
        if not meta.get(":alt"):
            errors.append(f"{page}: og:image needs og:image:alt")
        try:
            picture = Picture(target)
        except ValueError as e:
            errors.append(f"{target}: {e}")
            continue
        if (meta.get(":width"), meta.get(":height")) != (str(picture.width), str(picture.height)):
            errors.append(f"{page}: og:image:width/height {meta.get(':width')} x {meta.get(':height')}"
                          f" differ from {target} ({picture.width} x {picture.height})")
        if target.parent == site and target.stat().st_size > PREVIEW_BUDGET:
            errors.append(f"{target}: {target.stat().st_size} bytes, more than the budget of {PREVIEW_BUDGET}")
    app_pictures.check(errors)


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_store_url(gradle, errors):
    """The store address belongs to the app that is built: the applicationId in app/build.gradle.kts."""
    ids = APPLICATION_ID.findall(gradle.read_text(encoding="utf-8")) if gradle.is_file() else []
    if len(ids) != 1:
        errors.append(f"{gradle}: expected exactly one applicationId, found {len(ids)}")
    elif STORE_PREFIX + ids[0] != STORE_URL:
        errors.append(f"check_site.py: STORE_URL {STORE_URL} does not match the applicationId {ids[0]} in {gradle}")


def check_badge(page, tag, lang, site, errors):
    """One <img> of Google's badge: language, alt text, Google's file unchanged, proportions, size."""
    attrs = dict(ATTR.findall(tag))
    badge = BADGES.get(lang)
    src = attrs.get("src", "")
    if badge is None or not src.endswith(f"img/{lang}/{BADGE_NAME}"):
        errors.append(f"{page}: the badge must be the one of the page's language, img/{lang}/{BADGE_NAME}")
        return
    if attrs.get("alt") != badge.alt:
        errors.append(f"{page}: the badge needs alt=\"{badge.alt}\"")
    target = (page.parent / src).resolve()
    if not target.is_file():
        return  # check_pictures reports the missing file
    if sha256(target) != badge.sha256:
        errors.append(f"{target}: not Google's badge file unchanged (SHA-256 differs); never edit it")
        return
    try:
        picture = Picture(target)
        width, height = int(attrs.get("width", "0")), int(attrs.get("height", "0"))
    except ValueError as e:
        errors.append(f"{page}: badge {src}: {e}")
        return
    if not height or abs(width / height - picture.width / picture.height) > 0.02:
        errors.append(f"{page}: badge width/height {width} x {height} distort the file"
                      f" ({picture.width} x {picture.height})")
    elif height * badge.badge_rows / picture.height < MIN_BADGE_HEIGHT:
        errors.append(f"{page}: the badge is shown less than {MIN_BADGE_HEIGHT} px high")


def check_google_play(site, errors, gradle=GRADLE):
    """The store link, Google's badge, the trademark line and the offer of the start pages (W8)."""
    check_store_url(gradle, errors)
    pages = html_pages(site)
    for page in pages:
        text = page.read_text(encoding="utf-8")
        rel = page.relative_to(site).as_posix()
        for href in HREF.findall(text):
            if PLAY_LINK.match(href) and href != STORE_URL:
                errors.append(f"{page}: link {href} to Google Play must be exactly {STORE_URL}")
            if OTHER_STORE.match(href):
                errors.append(f"{page}: link {href} leads to another app store; the app is only on Google Play")
            if APP_FILE.search(href):
                errors.append(f"{page}: link {href} leads to an app file; the site offers no app files")
        badges = 0
        for tag in IMG.findall(text):
            if BADGE_NAME in tag:
                badges += 1
        linked = 0
        for a_attrs, tag in LINKED_IMG.findall(text):
            if BADGE_NAME not in tag:
                continue
            linked += 1
            if dict(ATTR.findall(a_attrs)).get("href") != STORE_URL:
                errors.append(f"{page}: the badge must link to {STORE_URL}")
            check_badge(page, tag, BADGE_PAGES.get(rel, "de" if rel.startswith("de/") else "en"), site, errors)
        if linked != badges:
            errors.append(f"{page}: every Google Play badge is a link to the store entry and nothing else")
        if rel in BADGE_PAGES and not badges:
            errors.append(f"{page}: the Google Play badge is missing")
        footer = FOOTER.search(text)
        visible = visible_text(text)
        footer_text = plain(footer.group(0)) if footer else ""
        for mark, line in TRADEMARKS:
            if (mark in visible or (badges and mark == "Google Play")) and line not in footer_text:
                errors.append(f"{page}: names {mark}, so its footer needs the line \"{line}\"")

    offers = {}
    for rel in START_PAGES:
        page = site / rel
        if not page.is_file():
            errors.append(f"{page}: start page missing")
            continue
        text = page.read_text(encoding="utf-8")
        found = []
        for block in JSON_LD.findall(text):
            try:
                data = json.loads(block)
            except json.JSONDecodeError:
                continue  # check_structured_data reports it
            if isinstance(data, dict) and data.get("@type") == "SoftwareApplication":
                found.append(data.get("offers"))
        offer = found[0] if found else None
        if not isinstance(offer, dict) or offer.get("@type") != "Offer" or offer.get("url") != STORE_URL:
            errors.append(f"{page}: the SoftwareApplication needs \"offers\": an Offer with url {STORE_URL}")
            continue
        price = offer.get("price", "")
        if not re.fullmatch(r"\d+\.\d{2}", price) or offer.get("priceCurrency") != "EUR":
            errors.append(f"{page}: the offer needs a price like \"5.00\" and priceCurrency EUR")
            continue
        euros = price[:-3] if price.endswith(".00") else price.replace(".", ",")
        if not re.search(rf"€\s?{re.escape(euros)}(?![\d,])|(?<![\d,]){re.escape(euros)}\s?€", visible_text(text)):
            errors.append(f"{page}: the price of the offer ({euros} €) is not visible on the page")
        offers[rel] = offer
    if len(set(json.dumps(o, sort_keys=True) for o in offers.values())) > 1:
        errors.append(f"{' and '.join(offers)}: the offers differ between the languages")
    for lang, badge in BADGES.items():
        path = site / "img" / lang / BADGE_NAME
        if not path.is_file():
            errors.append(f"{path}: Google's badge file is missing")


def main():
    site = Path("site")
    errors = []
    check_sitemap(site, errors)
    check_404(site, errors)
    check_structured_data(site, errors)
    check_verification_files(site, errors)
    check_pictures(site, errors)
    check_google_play(site, errors)
    for e in errors:
        print(f"::error::{e}")
    if errors:
        sys.exit(1)
    print("Sitemap, 404 page, structured data, pictures and the Google Play link are fine.")


if __name__ == "__main__":
    main()
