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
