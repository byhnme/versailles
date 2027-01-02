# Versailles

An Android e-book reader, EPUB toolkit and built-in web browser in one app. Kotlin UI with a Rust core.

- **Android:** 7.0 (API 24) or newer
- **CPU:** arm64-v8a only
- **Version:** 1.15.0

## Features

### Reading
- EPUB, PDF, CBZ, MOBI, AZW3, FB2, MHT/MHTML, HTML and TXT
- Read aloud (text-to-speech)
- Night filter, custom colors, Google Fonts and icon packs
- Reading statistics and reminders
- Indonesian and English interface
- Text zoom with one-tap reset; pinch zoom can be turned off
- In-app updates from GitHub Releases

### Library and tools
- OPDS catalogs (Project Gutenberg, Standard Ebooks and others)
- Save web pages and stories as EPUB, with images
- EPUB tools: merge, split by table of contents, edit metadata
- Trash for deleted books

### Browser
- Up to 100 tabs, incognito mode, reader mode, find in page
- Ad and tracker blocking with updatable filter lists
- DNS-over-HTTPS
- Video player with HLS and DASH support
- View or save all images on a page
- Default browser support
- Customizable navbar, tab bar and menu (press and drag to reorder)
- Configurable swipe gestures
- Bookmarks, history, backup and restore

### Downloads
- Queue with 1–6 parallel downloads
- Scheduled downloads
- Automatic retry (up to 100 attempts)
- Choose the destination folder for each browser download

### Privacy
- App lock with its own PIN, password or pattern (stored as a salted PBKDF2 hash)

## Install

Download `Versailles.apk` from the [Releases](../../releases/latest) page and allow installation from your browser or file manager.

## Build

Every push runs `.github/workflows/build.yml`, which tests and builds the Rust module, builds the APK and publishes it to the `latest` release.

Release builds are signed with your own key: set `KEYSTORE_FILE` and `KEYSTORE_PASSWORD` (key alias `versailles`). On GitHub, add the `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD` secrets.

To build locally you need JDK 17, the Android SDK and NDK, Gradle 8.7, Rust and `cargo-ndk`:

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi
cargo install cargo-ndk
(cd rust/epubcore && cargo test --release && \
  cargo ndk -t arm64-v8a -t armeabi-v7a -o ../../app/src/main/jniLibs build --release)
gradle assembleRelease
```

## Project structure

| Path | Contents |
| --- | --- |
| `app/src/main/java/` | Android app (Kotlin) |
| `app/src/main/assets/` | Default ad filter list and English translations |
| `rust/epubcore/` | Rust core: EPUB processing, OPDS, downloads, ad blocking, DNS |

## Known limitations

- Some sites, such as Standard Ebooks, may ask for human verification in the browser before a download.
- Scheduled downloads are lost when the device restarts.
- A forgotten app lock cannot be recovered without clearing the app data.

## Responsible use

Download and convert only content you have the right to access. Respect authors' copyright and each site's terms.

## Third-party software

AndroidX, AndroidX Media3, Material Components and AndroidSVG (Apache-2.0), and Rust crates mostly under MIT or Apache-2.0. Third-party components remain under their own licenses, and the restrictions in LICENSE do not apply to them.

Fonts (from Google Fonts) and icon packs (from Iconify / icones.js.org) are downloaded by the user inside the app and keep their own licenses. The icon pack dialog shows each pack's license. Some packs require attribution.

## License

- The unmodified app is free for **non-commercial** use only.
- You may modify it. Substantially modified versions may also be used commercially, as long as they keep the copyright notice, say they are modified and do not pose as the official app.
- EPUB files and other content have their own licenses. Check the license of each work.
- Whoever modifies the app is solely responsible for their version. The original author is not responsible for it.

See [LICENSE](LICENSE) for the full terms.
