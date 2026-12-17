# Social media share kit

Status: approved 2026-12-17, built in three pull requests: matchday announcement, then matchday and match results, then power rankings and standings.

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
| Match results | match detail | `match-results-render` | `match-results-portrait-render` |
| Power rankings | power rankings editor, "Social media" submits the current order | `power-rankings-render` | `power-rankings-portrait-render` |
| Standings | admin standings of a regular phase, combined table | `standings-render` (combined) | `standings-portrait-render` |

Playoff rounds have their own graphic services (`PlayoffRound*GraphicService`) on a different base. Their
kits follow after the matchday types. A season start post is left out, because no graphic exists for
it. An info graphic covers that case.

## Formats

- **Landscape 1920×1080 (16:9):** X, Facebook, Bluesky. The existing renders, unchanged.
- **Portrait 1080×1350 (4:5):** Instagram feed and YouTube Community. A new template per type that
  takes the same render model as its landscape template, so no new data preparation. Only the layout
  differs: logo and title on top, the list or table stacked below, larger type.
- **Long lists:** power rankings and standings with more than ten teams split into several portrait
  images of at most ten rows each (`-1.png`, `-2.png`), for an Instagram carousel. `SocialPages`
  decides the split and keeps the pages even (12 teams become 6 and 6). The template renders one
  page, and the preview shows the first one. Several pages download as one ZIP.
- **Power rankings order:** the order lives in the editor form until it is downloaded. The editor's
  "Social media" button submits it to a page that holds the kit for exactly that order; its preview
  and download URLs carry year, number, subtitle and the team IDs. The website has no rankings
  page, so the texts carry no link.

`SandboxedHtmlRenderer.screenshot` already takes width and height. `AbstractGraphicService` gets a
portrait variant of `renderScreenshot`. JPEG output is not needed: every platform accepts PNG for
manual uploads.

Portrait templates are classpath templates only. They are not template-manageable, so a custom
landscape template in the upload directory never renders at 1080×1350. Only a landscape download
goes through `BroadcastGraphicService`, which keeps it for racecast exactly like a Discord post does.
Previews and portraits are never kept, because racecast serves the kept file as its 16:9 graphic.

## Texts

`SocialCaptionService` builds the texts from the same data the graphic shows, in English.

| Variant | Platforms | Rules |
|---|---|---|
| Short | X, Bluesky | at most 280 characters with the link counted in full, which fits X and Bluesky (300), three hashtags; pairings beyond the limit become "and N more" |
| Long | Facebook, YouTube Community | two to four lines, the link, five hashtags |
| Instagram | Instagram | like Long, but "Link in bio" instead of the URL, because Instagram captions do not link |

Content per type, for example the short text of a matchday announcement:

```
Matchday 4 pairings are set: T-ALF vs T-BRV, T-CHA vs T-DEL and 4 more
https://…/season/2027-1/matchday/matchday-4.html
#CTC #GT7 #SimRacing
```

A lead that does not fit even without pairings is cut with "…"; a link too long to leave room for
the hashtags drops them.

- Team names use the short names the graphics use.
- Start times follow the graphics: Europe/London.
- The link is the public page, built by `SiteProfileLinks` from `ctc.site.public-base-url` with the
  generator's own paths. A matchday links `season/<slug of the season display label>/matchday/<slug
  of the matchday label>.html`. Only seasons the website publishes (`StatsSeasonService.counted()`)
  get a link. Without a public base URL the text has no link line. A test generates the site and
  checks that every such link names a written page.
- Hashtags are a fixed list in code. Making them configurable can come later.

The texts are proposals. The admin edits them in a textarea before copying. Nothing is stored.

## Admin UI

A "Social media" disclosure (`<details>`) next to the existing graphic downloads of each source page.
It holds:

- a preview of both formats, loaded on opening, with "Download 16:9" and "Download 4:5" buttons
  (several portrait files as ZIP)
- one labeled textarea per platform group with a "Copy" button

Previews come from a GET endpoint per source (`/admin/matchdays/{id}/social/pairings.png?format=`)
that renders without side effects and sends `Cache-Control: no-store`. The script sets the image
sources when the section opens for the first time, so a page load renders nothing. Without
JavaScript the section links both previews instead. The copy buttons use `navigator.clipboard` and
appear only where it works. The textareas stay selectable and the downloads stay native POST forms
with CSRF.

Renders run on request, like the current downloads. Only a landscape download of a kind racecast
lists (pairings, power rankings, regular season standings) goes through `BroadcastGraphicService`,
which keeps it in `BroadcastGraphicStore`. Previews and portraits are never kept. None of them are
part of backups.

## Architecture

- `SocialShareService` (`admin.service`) prepares per source the view model: whether the kit applies
  and the three texts. Controllers stay thin.
- `SocialGraphicService` chooses the render per format and decides which render is kept.
- The page section is the fragment `admin/fragments/social-share :: kit(...)`, shared by all sources.
- Each existing graphic service gets a `generate…Portrait(s)` method that renders the portrait
  template with the model of its landscape method.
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
