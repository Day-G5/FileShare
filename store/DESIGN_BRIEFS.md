# Design Briefs

Visual identity: original. Primary color teal #0E7C66. Keep the look simple, flat, and recognizable at small sizes. Do not imitate the logos, icons, color schemes, or layouts of any other file-sharing or transfer app. Use only original shapes and the FileShare name.

Suggested palette:
- Primary: #0E7C66 (teal)
- Dark teal for contrast: #0A5A4B
- Light surface: #E8F4F1
- Accent (use sparingly): #F2A541 (amber)
- Text on light: #12211E

## 1. Adaptive app icon

Deliverables:
- Store icon: 512 x 512 px PNG, 32-bit, no transparency, no rounded corners (Play applies its own mask).
- Adaptive icon layers for Android: foreground and background, each 432 x 432 px canvas, with the artwork inside the 288 x 288 px safe zone at the center.
- Monochrome layer for themed icons (Android 13+): single-color silhouette of the foreground, 432 x 432 px.

Concept:
- Background layer: solid teal #0E7C66, or a very subtle flat gradient to #0A5A4B.
- Foreground layer: a simple original mark, such as two rounded nodes connected by a short arc or a pair of arrows forming a loop, suggesting two phones linked directly. Keep it to 2 to 3 shapes.
- Avoid: letters that look like a known brand, arrows forming a generic "share" glyph that matches other apps, paper-plane or tilted-document motifs, and any shape close to a well-known transfer app's icon.

Checks:
- Readable at 48 px.
- Works as a single-color monochrome silhouette.
- Passes a test in circle, squircle, and square masks.

## 2. Feature graphic

- Size: 1024 x 500 px, PNG or JPG, no transparency.
- Text: "FileShare" wordmark and a short line: "Share files offline. No data used."
- Layout: teal background, the app icon mark at left, two phone outlines at right with a simple dotted line between them.
- Keep important content away from the edges (at least 40 px margin).
- Do not include Play badges, price text, or claims like "fastest."

## 3. Phone screenshots (4 to 6 required, 1080 x 1920 px or 1080 x 2400 px)

Each screenshot should use the real app UI with a caption bar at the top. Captions are short, plain, and accurate.

1. Caption: "Send files without mobile data." Screen: Home with the Send action selected.
2. Caption: "Scan a QR code to connect." Screen: sender's QR code screen, with the receiver's camera scanner preview beside it (two-device mockup or split frame).
3. Caption: "See progress for every file." Screen: active transfer list with progress bars and per-file status.
4. Caption: "Share to a computer's browser." Screen: Share to PC screen showing the address and QR code.
5. Caption: "Pick photos, music, documents, or apps." Screen: the source picker with Photos/Videos, Music, Docs/Files, and Apps tiles.
6. Caption: "Your history stays on your phone." Screen: History list with a Clear history option visible.

Style rules:
- Caption text: dark text on a light surface (#E8F4F1) or white text on teal (#0E7C66). Minimum 48 px font on the 1080 px wide canvas.
- Use the same caption position and device frame on all screenshots.
- Use sample file names and generic content only. No real personal photos, names, or contact details.
- Do not show ads in screenshots.
- Do not show any third-party app names, logos, or competitor comparisons.

## Accessibility notes for all assets

- Text contrast must meet WCAG AA (4.5:1 for body text, 3:1 for large text).
- Do not rely on color alone to communicate state.
