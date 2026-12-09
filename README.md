# Screenshot Editor

A private, offline screenshot and image annotation editor for Android. A replacement for Google Markup.

- **No internet permission.** The app cannot send anything anywhere. No accounts, analytics, ads or crash reporting, and no Google Play Services.
- **No storage permission.** Images come in through the share sheet, "Edit" / "Open with", or the system photo picker. Copies are saved through MediaStore.
- **Metadata is stripped.** Saved, shared and copied images are re-encoded from pixels, so EXIF data (location, camera, time) from the original is never carried over.
- **Redaction is real.** Black box and pixelate overwrite the pixels in the image itself, flattening everything drawn so far. Nothing underneath survives in the exported file. Black box is the safest. Pixelation uses large averaged blocks, but a black box reveals nothing at all.
- Excluded from Google cloud backup and device transfer.

## Tools

Crop (free, original, square, 4:3, 3:4, 16:9, 9:16), pen, highlighter, eraser (removes whole strokes, shapes or text), text (tap to add, tap to edit, drag to move), box, arrow and redact. Colour and size picker, undo/redo, two-finger pinch to zoom and pan.

**Save** writes a new copy to `Pictures/Screenshots edited` and never changes the original. **Share** and **Copy** go through a temporary file in the app's cache, which is cleared after a day.

Screenshots stay PNG (lossless). JPEG, HEIC and AVIF photos are saved as JPEG.

## Using it after a screenshot

- From the screenshot preview or any gallery app, use **Share → Screenshot Editor**, or **Edit / Open with → Screenshot Editor**.
- On Pixel phones the screenshot preview's edit (pencil) button opens Google Markup while it is installed. To send that button to the system chooser instead, disable Markup: Settings → Apps → Markup → Disable.

## Build

```bash
JAVA_HOME=/path/to/jdk-21 ./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Kotlin and Jetpack Compose, AndroidX only. The release APK is signed with the debug key so it can be sideloaded. Use your own signing key before distributing it.

## License

MIT
