# Social media share kit

Status: draft, 2026-12-17

## Goal

Admins post CTC news on Instagram, Facebook, X, YouTube Community and Bluesky by hand. For each
post the admin should find, on the page where the graphic already lives, everything the post needs:
the graphic in the right format and a ready English text per platform, with the website link.

Direct posting through platform APIs is out of scope. Nothing leaves the CTC Manager except
through the admin's download and copy actions.

## Post types

| Post | Source page | Landscape graphic (exists) | Portrait graphic (new) |
|---|---|---|---|
| Matchday announcement | matchday detail | `matchday-pairings-render` | `matchday-pairings-portrait-render` |
| Matchday results | matchday detail | `matchday-results-render` | `matchday-results-portrait-render` |
| Match results | matchday detail, per match | `match-results-render` | `match-results-portrait-render` |
| Power rankings | power rankings editor | `power-rankings-render` | `power-rankings-portrait-render` |
| Standings | season detail | `standings-render` | `standings-portrait-render` |

Playoff rounds reuse the matchday types through their existing playoff services. A season start post
is left out, because no graphic exists for it. An info graphic covers that case.

## Formats

- **Landscape 1920×1080 (16:9):** X, Facebook, Bluesky. The existing renders, unchanged.
- **Portrait 1080×1350 (4:5):** Instagram feed and YouTube Community. A new template per type that
  takes the same render model as its landscape template, so no new data preparation. Only the layout
  differs: logo and title on top, the list or table stacked below, larger type.
- **Long lists:** power rankings and standings with more than ten teams split into several portrait
  images of at most ten rows each (`-1.png`, `-2.png`), for an Instagram carousel. The service
  decides the split. The template renders one page.

`SandboxedHtmlRenderer.screenshot` already takes width and height. `AbstractGraphicService` gets a
portrait variant of `renderScreenshot`. JPEG output is not needed: every platform accepts PNG for
manual uploads.

## Texts

`SocialCaptionService` builds the texts from the same data the graphic shows, in English.

| Variant | Platforms | Rules |
|---|---|---|
| Short | X, Bluesky | at most 280 characters with the link counted as 23 (X), three hashtags |
| Long | Facebook, YouTube Community | two to four lines, the link, five hashtags |
| Instagram | Instagram | like Long, but "Link in bio" instead of the URL, because Instagram captions do not link |

Content per type, for example a matchday announcement:

```
Matchday 4 is set. 6 matches, Friday 20:00 UK.
T-ALF vs T-BRV, T-CHA vs T-DEL, …
Full schedule: https://…/season/2027-1/matchday/matchday-4.html
#CTC #GT7 #GranTurismo7 #SimRacing #Esports
```

- Team names use the short names the graphics use.
- Start times follow the graphics: Europe/London.
- The link is the public page of the matchday, standings or power rankings season, built like
  `SiteProfileLinks` from `ctc.site.public-base-url` and stored slugs. Without a public base URL, or
  for a page the site does not have, the text has no link line.
- Hashtags are a fixed list in code. Making them configurable can come later.

The texts are proposals. The admin edits them in a textarea before copying. Nothing is stored.

## Admin UI

A "Social media" disclosure (`<details>`) next to the existing graphic downloads of each source page.
It holds:

- a preview of both formats, loaded on opening, with "Download 16:9" and "Download 4:5" buttons
  (several portrait files as ZIP)
- one labeled textarea per platform group with a "Copy" button

The copy buttons use `navigator.clipboard`. Without JavaScript the textareas stay selectable and the
downloads stay native forms. Downloads reuse the existing POST download pattern with CSRF.

Renders run on request, like the current downloads, and go through `BroadcastGraphicStore` like
other broadcast renders. They are not part of backups.

## Architecture

- `SocialShareService` (`admin.service`) prepares per source the view model: available formats,
  download URLs and the three texts. Controllers stay thin.
- Each existing graphic service gets a `portrait(...)` method that renders the portrait template
  with the model of its landscape method.
- `SocialCaptionService` holds the text rules and is unit tested without Spring.
- Templates stay logic-free: the service prepares every string.

## Tests

- Unit: caption length rules per platform, link presence with and without a public base URL, hashtag
  list, row splitting for long lists.
- Integration: the download endpoints return PNGs of 1080×1350, a ZIP for split lists, CSRF required.
- Visual: every portrait template checked with playwright-cli on seeded dev data, including long team
  names and twelve teams.

## Out of scope

- Posting through platform APIs, scheduling, storing posted state.
- Per-page preview images on the public website. That follows this kit and reuses its graphics.
- Season start posts.
