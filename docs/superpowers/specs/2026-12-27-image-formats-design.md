# WebP and AVIF images design

Status: approved by the owner on 2026-12-27.

## Intent

WebP and AVIF are common formats today. The app should accept both wherever it takes images and use
them correctly in its own graphics.

## Today

- Uploads of logos, cars, tracks and race attachments accept WebP but not AVIF.
- Graphics are rendered by Chromium, which reads both formats including transparency. Checked with
  the bundled browser on 2026-12-27.
- Two places decode images in Java, which reads neither format: the car cutout
  (`CarCutoutService`) and the brightening of dark track logos in trailers (`TrailerSceneModel`). A
  WebP studio image gives no cutout, and a dark WebP logo stays dark.

## Goals

- Every image upload accepts PNG, JPEG, WebP and AVIF, and GIF where it is accepted today.
- Cutouts and trailer logos work with all of them.
- Existing files stay as they are.

## Non-goals

- Generated graphics as WebP or AVIF. They stay PNG for Discord, OBS and social media.
- Converting images that are already stored.
- Animated images. Conversion to PNG and manual cutouts refuse animated WebP and AVIF files. Elsewhere
  they are stored unchanged.

## Approaches

1. **Keep the uploaded file and convert to PNG only where Java needs pixels (chosen).** The bundled
   Chromium does the conversion. No new dependency, and photos keep their small size on the website.
2. Convert every upload to PNG. One format everywhere, but photos grow several times in size.
3. A Java library for WebP and AVIF. Adds native code to maintain for two places.

## Design

- `ImageContent` recognises AVIF by its leading bytes and reads its size from the header, as it does
  for the other formats. The content decides the format, not the file name.
- Upload fields, checks, messages, the type of embedded images and the website's list of published
  file types include AVIF.
- A converter turns WebP or AVIF bytes into PNG in the sandboxed browser. It checks the size in the
  header first and rejects images above the limit before decoding. The cutout and the trailer logo
  use it.
- A file that cannot be decoded is rejected with a message that names the file.

## Tests

- Real WebP and AVIF files, with and without transparency, for upload, team card, matchday graphic,
  cutout, trailer logo and website.
- Damaged, disguised, animated and oversized files.

## Left to the builder

Where the converter lives and how it shares the browser with the graphics.
