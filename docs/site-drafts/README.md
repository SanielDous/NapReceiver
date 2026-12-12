# Drafts for the project site

These pages are **not published**. They lie outside `site/` on purpose, so that nothing with
placeholders can go live by accident.

| File | Final place | Content |
|---|---|---|
| `impressum.html` | `site/de/impressum.html` | Legal notice (Impressum), German |
| `legal-notice.html` | `site/legal-notice.html` | Legal notice, English |

Whether the site needs a legal notice at all is still open (spec, section 12.6, "Zu klären vor
der Veröffentlichung"). These drafts are no legal advice; check the wording before publishing.

## How to publish

1. Replace every `[PLACEHOLDER: ...]` and `[PLATZHALTER: ...]` with the real details: name,
   postal address and e-mail address. Check whether more details are needed.
2. Remove the comment at the top of each file and the line `<meta name="robots" content="noindex">`.
3. Move `impressum.html` to `site/de/impressum.html` and `legal-notice.html` to
   `site/legal-notice.html`. The links in both files are already written for those places.
4. Add a footer link after "Privacy" / "Datenschutz" on every page of `site/`: "Legal notice"
   (`legal-notice.html`) on the English pages, "Impressum" (`impressum.html`) on the German
   pages.
5. Add both pages to `site/sitemap.xml`, with the `hreflang` links like the other pairs.
6. In the privacy policies (`site/privacy.html`, `site/de/datenschutz.html`), name the
   controller with a link to the legal notice under "Who is responsible" / "Wer verantwortlich ist".
7. Update W6 in `docs/Spezifikation.md`.
