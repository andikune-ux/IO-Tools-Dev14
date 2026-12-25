# Third-party software notices

## NewPipe Extractor

IO Tools uses NewPipe Extractor only to resolve downloadable media streams.

- Upstream: https://github.com/TeamNewPipe/NewPipeExtractor
- Version: v0.27.1
- Dependency: `com.github.teamnewpipe:NewPipeExtractor:v0.27.1`
- License: GNU General Public License v3.0 or later (GPL-3.0-or-later)

Search, playlist browsing, channel browsing, and other NewPipe application features are not integrated. Actual file transfer, validation, progress reporting, cancellation, and storage use IO Tools' existing download manager.

NewPipe Extractor requires core-library desugaring with the NIO support artifact when used with minSdk below 33. Required Rhino keep rules are included in the app's ProGuard configuration.

IO Tools is distributed under GPL-3.0. Corresponding source code and required notices must accompany distributed binaries.

## UC Drive public-share API integration

The UC Drive international public-share resolver is implemented in Kotlin using the public-share request flow and endpoint behavior documented by:

- Upstream project: https://github.com/yaichi-jk/uc-drive-downloader
- Copyright: (c) 2026 Jhon_Wilmer_JK (yaichi-jk)
- License: MIT
- Scope: public share token, folder listing, and direct download URL resolution.

The integration is a Kotlin implementation and does not bundle the upstream Python package or a Python runtime. It is not affiliated with or endorsed by UC Web / Alibaba Group.

MIT License notice:

Copyright (c) 2026 Jhon_Wilmer_JK (yaichi-jk)

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## Terminal emulator and PTY library

IO Tools vendors the Apache-2.0 `terminal-view` and `terminal-emulator` modules from Termux as an embedded terminal renderer/emulator and pseudoterminal (PTY) bridge. Their Java sources are under `app/src/main/java/com/termux/`; the native PTY bridge is built from `app/src/main/cpp/termux.c`. IO Tools does not bundle the Termux application, its package manager, or its Linux bootstrap.

- Upstream: https://github.com/termux/termux-app
- Pinned upstream commit: https://github.com/termux/termux-app/commit/8629e632fcb95da272221be327db653fb24befe9
- Modules: `terminal-view`, `terminal-emulator`
- License: Apache License 2.0 (the upstream repository explicitly identifies these two modules as Apache-2.0 exceptions to the GPL-3.0-only application license).
- Runtime: launches only Android's system shell at `/system/bin/sh`; it does not execute downloaded binaries from the app's writable data directory.

The upstream Apache-2.0 license text is included in `app/licenses/Apache-2.0-Terminal-Emulator.txt`. No Termux app code or Termux package bootstrap is included.

## AndroidSVG

Icon Studio uses AndroidSVG to render SVG icon data into raster images for PNG and JPG export.

- Upstream: https://github.com/BigBadaboom/androidsvg
- Version: 1.4
- Dependency: `com.caverock:androidsvg-aar:1.4`
- License: Apache License 2.0

Icon data is retrieved on demand from the Iconify API. Each icon collection retains its own license and author metadata; the tool displays the collection license when available. Iconify does not grant a blanket license over every third-party icon set.
