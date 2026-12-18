#!/usr/bin/env python3
"""Checks the sitemap and the 404 page of the project site (spec W1d, W6).

Run from the repository root: python3 -I .github/site/check_site.py

The sitemap:
- lists every page under site/ except 404.html, and nothing else;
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
"""

import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

BASE = "https://sanieldous.github.io/NapReceiver/"
PREFIX = "/NapReceiver/"
NS = {"s": "http://www.sitemaps.org/schemas/sitemap/0.9", "x": "http://www.w3.org/1999/xhtml"}
DATE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
ALTERNATE = re.compile(r"<link\s+rel=\"alternate\"\s+hreflang=\"([^\"]+)\"\s+href=\"([^\"]+)\"\s*>")
LINK = re.compile(r"\b(?:href|src)=\"([^\"]*)\"")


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
        if path.name == "404.html":
            errors.append(f"{loc}: the 404 page does not belong in the sitemap")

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

    pages = {p for p in site.rglob("*.html") if p.name != "404.html"}
    for p in sorted(pages - listed):
        errors.append(f"{p}: page missing in the sitemap")


def check_404(site, errors):
    page = site / "404.html"
    text = page.read_text(encoding="utf-8")
    if '<meta name="robots" content="noindex">' not in text:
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


def main():
    site = Path("site")
    errors = []
    check_sitemap(site, errors)
    check_404(site, errors)
    for e in errors:
        print(f"::error::{e}")
    if errors:
        sys.exit(1)
    print("Sitemap and 404 page are fine.")


if __name__ == "__main__":
    main()
