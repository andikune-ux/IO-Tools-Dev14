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
