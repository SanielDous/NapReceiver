"""The site loads nothing from elsewhere (spec W1, privacy page: "the site loads nothing from other
servers"). Called by check_site.py; the cases are in test_outside.py.

A browser loads what a page names in src, srcset, poster or data, in the href of anything but a
link to follow (<a>, <area>), in url() and @import of a stylesheet or a style attribute, and what a
form sends its answers to. All of that must be a file of the site: a relative address, or a data:
URL inside the page. Only <link rel="canonical"> and <link rel="alternate"> may name the site's
own absolute address (BASE); they are read by search engines, never loaded by the browser.
Refused outright: <base>, which would move every relative address elsewhere, plugins and media
(<object>, <embed>, <video>, <audio>, <source>, <track>, <frame>, <portal>, <applet>) and
<meta http-equiv="refresh">, which sends the reader on by itself. A <form> may only send to the
site itself; the site has none today.
"""

import re
from html.parser import HTMLParser

BASE = "https://sanieldous.github.io/NapReceiver/"
SCHEME = re.compile(r"^[a-zA-Z][a-zA-Z0-9+.-]*:")
REFUSED = {"base", "object", "embed", "video", "audio", "source", "track", "frame", "frameset", "portal", "applet"}
LOADED = ("src", "poster", "data", "background", "lowsrc", "dynsrc", "longdesc", "manifest", "ping")
FOLLOWED = {"a", "area"}
SEARCH_ONLY = {"canonical", "alternate"}
CSS_URL = re.compile(r"url\(\s*(['\"]?)(.*?)\1\s*\)", re.IGNORECASE | re.DOTALL)
CSS_IMPORT = re.compile(r"@import\s+(?:url\(\s*)?(['\"]?)([^'\")\s;]*)\1", re.IGNORECASE)
CSS_COMMENT = re.compile(r"/\*.*?\*/", re.DOTALL)
CSS_IMPORT_RULE = re.compile(r"@import\b[^;]*;?", re.IGNORECASE)


def local(address, data_ok=True):
    """A file of the site: no scheme and no // at the start; data: only where it is allowed."""
    address = address.strip()
    if address.startswith(("//", "\\\\", "/\\", "\\/")):
        return False
    if SCHEME.match(address):
        return data_ok and address.lower().startswith("data:")
    return True


def css_problems(text, where):
    """Every url() and @import of a stylesheet or style attribute that leads outside the site."""
    text = CSS_COMMENT.sub("", text)
    found = []
    for match in CSS_IMPORT.finditer(text):
        if not local(match.group(2), data_ok=False):
            found.append(f"{where}: @import of {match.group(2)} loads a stylesheet from elsewhere")
    for match in CSS_URL.finditer(CSS_IMPORT_RULE.sub("", text)):
        if not local(match.group(2)):
            found.append(f"{where}: url({match.group(2)}) loads from elsewhere")
    return found


class _Page(HTMLParser):
    def __init__(self, where):
        super().__init__(convert_charrefs=True)
        self.where = where
        self.found = []
        self.in_style = False

    def handle_starttag(self, tag, attrs):
        values = {name: (value or "") for name, value in attrs}
        where = f"{self.where}: <{tag}>"
        if tag in REFUSED:
            self.found.append(f"{where} is not allowed: the site loads nothing from elsewhere and embeds no media")
        if tag == "meta" and values.get("http-equiv", "").strip().lower() == "refresh":
            self.found.append(f"{where} with http-equiv=\"refresh\" is not allowed")
        if tag == "style":
            self.in_style = True
        for name in LOADED:
            if name in values and not local(values[name]):
                self.found.append(f"{where} {name}=\"{values[name]}\" loads from elsewhere")
        for name in ("srcset", "imagesrcset"):
            for candidate in filter(None, (part.strip().split(" ")[0] for part in values.get(name, "").split(","))):
                if not local(candidate):
                    self.found.append(f"{where} {name} names {candidate}, outside the site")
        if "href" in values and tag not in FOLLOWED:
            rels = set(values.get("rel", "").lower().split())
            href = values["href"]
            own = tag == "link" and rels and rels <= SEARCH_ONLY and href.startswith(BASE)
            if not own and not local(href, data_ok=False):
                self.found.append(f"{where} href=\"{href}\" loads from elsewhere")
        if tag == "form" and not local(values.get("action", ""), data_ok=False):
            self.found.append(f"{where} sends its answers to {values['action']}, outside the site")
        if "formaction" in values and not local(values["formaction"], data_ok=False):
            self.found.append(f"{where} formaction=\"{values['formaction']}\" sends answers outside the site")
        if "style" in values:
            self.found += css_problems(values["style"], f"{where} style")

    def handle_startendtag(self, tag, attrs):
        self.handle_starttag(tag, attrs)
        if tag == "style":
            self.in_style = False

    def handle_endtag(self, tag):
        if tag == "style":
            self.in_style = False

    def handle_data(self, data):
        if self.in_style:
            self.found += css_problems(data, f"{self.where}: <style>")


def page_problems(text, where):
    """Everything in one HTML page that would load from or send to another server."""
    parser = _Page(where)
    parser.feed(text)
    parser.close()
    return parser.found


def check(site, pages, errors):
    for page in pages:
        errors.extend(page_problems(page.read_text(encoding="utf-8"), str(page)))
    for sheet in sorted(site.rglob("*.css")):
        errors.extend(css_problems(sheet.read_text(encoding="utf-8"), str(sheet)))
