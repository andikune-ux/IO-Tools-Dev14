# Short Link Bypass — Provider Implementation Matrix

Scope is intentionally limited to the providers already recognized by NSiO, plus SFL (`sfl.gl`). Do not add unrelated shortener domains.

## Existing provider inventory

| Provider | Existing resolver behavior | Proposed Kotlin path | Status / limitation |
|---|---|---|---|
| bit.ly | Generic HTTP redirects | Keep generic redirect handling | No dedicated API integration needed; live sample required |
| tinyurl.com | Generic HTTP redirects | Keep generic redirect handling | Live sample required |
| t.co | Generic HTTP redirects | Keep generic redirect handling | Live sample required |
| is.gd | Generic HTTP redirects | Keep generic redirect handling | Live sample required |
| cutt.ly | Generic HTTP redirects | Keep generic redirect handling | Live sample required |
| rebrand.ly | Generic HTTP redirects | Keep generic redirect handling | Live sample required |
| shorturl.at | Generic HTTP redirects | Keep generic redirect handling | Live sample required |
| v.gd | Generic HTTP redirects | Keep generic redirect handling | Live sample required |
| linkvertise.com | Generic redirects + static HTML hints only | Three-stage first-party GraphQL flow (`getDetailPageContent` → `completeDetailPageContent` → `getDetailPageTarget`) with in-memory cookies and strict final URL validation | Kotlin three-stage handler added; fails closed on missing tokens, GraphQL errors, or unsafe destination; live sample required |
| ouo.io / ouo.press | Generic redirects + static HTML hints | Improve provider-specific HTML extraction only when fixtures prove it | Kotlin static meta/JavaScript extraction added with fixture tests; no form submission or challenge circumvention |
| exe.io | Generic redirects + static HTML hints | Keep generic until a verified native handler is found | No verified handler in audited source |
| shrinkme.io | Generic redirects + static HTML hints | Browser fallback if the service requires page interaction | KaramelliS classifies it fallback-only; no automatic bypass claim |
| adf.ly | Generic redirects + static HTML hints | Local ysmm decoder only if valid fixtures and current samples pass | Kotlin ysmm decoder added with deterministic fixture tests; live provider not yet verified |
| sfl.gl (added) | Generic redirects + static HTML hints | Dedicated WebView flow; observe only the SFL page and its explicit navigation controls | Provider detection added; bypass flow not implemented |

## SFL implementation boundary

The audited `hollow.node` userscript is a DOM automation script. It modifies global timers and suppresses `window.open`, which is too invasive to port as-is. NSiO should instead use an isolated WebView flow that:

- matches only `sfl.gl` and its verified first-party redirect hosts;
- does not globally accelerate timers or disable popup handling;
- detects and presents the page's normal continuation controls;
- observes final top-level navigation and validates the destination with the existing HTTP(S), DNS, and redirect safety rules;
- stops on CAPTCHA, login, or any explicit human-verification challenge rather than attempting to defeat it.

No external bypass relay, account login, or API key is allowed.

## Security requirements

- Preserve URL normalization and reject non-HTTP(S), userinfo, nonstandard ports, private/local/reserved destinations, and redirect loops.
- Validate every redirect hop, including browser-to-resolver handoff.
- Match provider hostnames by exact host or dot-delimited subdomain; never substring-match an arbitrary URL.
- Do not import Python, shell out to curl, or add a runtime dependency on userscripts.
- Do not send the submitted short URL or its tokens to a third-party bypass service.
- Keep response size and redirect limits.

## Verification matrix

A provider is not marked supported until both deterministic unit tests and a live, user-provided sample pass.

| Test level | Required evidence |
|---|---|
| Unit | Host recognition, domain-boundary rejection, URL parsing, decoder/form fixture behavior, unsafe destination rejection |
| Mock HTTP | Redirect chains, relative Location, cookies where legitimately required, HTTP errors, oversized bodies, loops |
| Live provider | A current sample URL resolves to the expected destination on a clean network, without account/API key/third-party relay |
| Android | WebView fallback lifecycle, back navigation, popup handling, timeout/cancellation, final URL safety validation |
| Regression | Existing LinkBypassResolver tests and full project unit/build workflows pass |

## Current progress

- [x] Add SFL to provider recognition.
- [x] Add tests for SFL recognition and reject lookalike hostnames.
- [x] Port AdFly ysmm decoding into Kotlin with strict URL validation and deterministic fixture tests.
- [x] Implement three-stage first-party Linkvertise GraphQL flow with cookie continuity and strict destination validation.
- [x] Add fixture-backed Ouo static meta/JavaScript extraction tests.
- [ ] Verify Exe.io and ShrinkMe behavior with current sample links.
- [ ] Implement isolated SFL WebView fallback.
- [ ] Run full Gradle unit tests and Android build.
- [ ] Run live provider tests using current sample URLs.

## Upstream attribution and license handling

The KaramelliS reference project declares MIT. The Linkvertise GraphQL lookup structure was independently reimplemented from [warungerik/bypass-linkvertise](https://github.com/warungerik/bypass-linkvertise), which declares MIT; retain its copyright and license notice if redistributing copied portions. The AdFly ysmm decoding algorithm was adapted into Kotlin; retain attribution to [KaramelliS/shortlink-bypass](https://github.com/KaramelliS/shortlink-bypass) and its MIT license when redistributing this adaptation. The SFL userscript reference declares GPL-3.0; do not copy its implementation into this project without a separate GPL compatibility decision. This matrix records behavior and integration requirements, not copied source code.
