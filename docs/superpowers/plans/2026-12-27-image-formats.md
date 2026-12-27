# WebP and AVIF Images Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every image upload accepts WebP and AVIF, and all graphics, cutouts and trailers use them correctly.

**Architecture:** `ImageContent` stays the single place that recognises formats and gains AVIF and a media type. Uploaded files are stored unchanged. A converter renders WebP or AVIF to PNG through the existing `SandboxedHtmlRenderer` for the two places that read pixels in Java.

**Tech Stack:** Java 25, Spring Boot 4, Playwright Chromium, Thymeleaf.

**Spec:** `docs/superpowers/specs/2026-12-27-image-formats-design.md`

## Global Constraints

- No new dependency and no migration.
- Generated graphics stay PNG. Stored files are not converted.
- Uploads: PNG, JPEG, WebP, AVIF; GIF and PDF only where accepted today; at most 10 MB.
- Conversion limit: 40 million pixels, read from the header before decoding.
- The content decides the format, not the file name.
- Repository `CLAUDE.md` applies: tags, Given-When-Then, no comment pollution, no disabled tests.

## Review Focus

- AVIF with several `ispe` boxes (grid or thumbnail): the largest one is the image size.
- A PNG named `.avif` or an HTML file named `.webp`: rejected with the file name in the message.
- A valid header with damaged image data: an error, never an empty transparent PNG.
- Transparent WebP logo on a team card: the background stays visible.
- AVIF file served by `/uploads/**` and the attachment download: content type `image/avif`.

---

### Task 1: Recognise AVIF

**Files:** Modify `domain/service/ImageContent.java`, `trailer/TrailerSceneModel.java:200-216`. Test `ImageContentTest`. Create `src/test/resources/images/{opaque,alpha}.{webp,avif}` at 64x48 px, `alpha` with a transparent left half.

**Interfaces:**
- Produces: `Format.AVIF`, `Format.mediaType(): String` (`image/png`, `image/jpeg`, `image/webp`, `image/avif`), `Format.extension()` returning `.avif`.

- [ ] Tests: `givenAvif_whenDetecting_thenFormatAndSizeAreRead` (AVIF, 64x48 for both files), `givenAvifWithThumbnailSize_whenReadingDimensions_thenTheLargestCounts`, `givenTruncatedAvif_whenReadingDimensions_thenRejected`, `givenEachFormat_whenAskedForMediaType_thenItIsTheStandardOne`. Run `./scripts/test-feedback.py unit ImageContentTest`, expect failures.
- [ ] Implement. AVIF: box `ftyp` at offset 4 with major or compatible brand `avif` or `avis`. Size: scan for `ispe` boxes, width and height are the big-endian integers at 8 and 12 bytes after the box type start; take the largest area.
- [ ] Replace the switch in `TrailerSceneModel.upload` with `mediaType()`. Run the test, expect pass. Commit.

### Task 2: Accept both formats in every upload

**Files:** Modify `FileStorageService` (types, extensions, both messages, `storeImage`), `CatalogImageService:286`, `RaceAttachment:44`, `RaceAttachmentService` (download type), `SiteLogos:14`, `SitePublicationService:43`, `TeamCardService.encodeLogoBase64`, and the `accept` lists and hints in `race-detail`, `team-form`, `track-form`, `car-form`, `season-detail`, `fragments/catalog-gallery`. Tests `FileStorageServiceTest`, `CatalogImageServiceTest`, one controller test.

**Interfaces:**
- Consumes: `ImageContent.detect`, `Format.mediaType()`.
- Produces: `FileStorageService.storeImage` stores AVIF and WebP under their own extension.

- [ ] Tests: AVIF and WebP are stored and returned byte for byte; a PNG named `logo.avif` and text named `logo.webp` are rejected with the file name; GIF still works for a team logo; the attachment download and `/uploads/teams/...avif` answer `image/avif`; the site copies an AVIF logo. Run, expect failures.
- [ ] Implement. `storeImage` compares `ImageContent.detect` with the extension; GIF is checked by its leading `GIF8`. `encodeLogoBase64` uses `mediaType()`, else the probed type. Before editing, `grep -rniE "webp|probeContentType" src/main` for missed places.
- [ ] Run, expect pass. Commit.

### Task 3: Convert for Java

**Files:** Create `domain/service/PngConverter.java` (interface) and `admin/service/ChromiumPngConverter.java`; modify `CarCutoutService:66`, `TrailerSceneModel:169`, `pom.xml` (JaCoCo exclude), `.claude/rules/catalog-media.md`. Test `ChromiumPngConverterE2ETest` (`@Tag("e2e")`), `CarCutoutServiceTest`, `TrailerSceneModelTest`.

**Interfaces:**
- Produces: `PngConverter.toPng(byte[] image): byte[]`. PNG, JPEG and GIF come back unchanged. Throws `BusinessRuleException` for unreadable or too large images.

- [ ] Tests: `alpha` in both formats becomes a 64x48 PNG that is transparent at (5,24) and opaque at (50,24); header size above 40 million pixels is rejected without starting the browser; damaged data is rejected; a WebP studio image yields a cutout; a dark AVIF track logo is brightened. Run, expect failures.
- [ ] Implement with `SandboxedHtmlRenderer`: a page of the image's size holding only the image, transparent background. Add a check there that the image was decoded, and keep JavaScript of the page disabled.
- [ ] Use it before both `ImageIO.read` calls. Run, expect pass. Commit.

### Task 4: Prove it in graphics and document it

**Files:** Extend `TeamCardGraphicE2ETest` or the closest existing graphics test; modify `README.md`; wiki after the merge.

- [ ] Test: a team card and a matchday graphic with an AVIF and a WebP logo show the logo's color inside its area and the card's background in the transparent half.
- [ ] Run the affected unit, integration and browser tests, inspect the card, write docs, commit.
