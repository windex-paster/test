# Deezer Module for Mochy

Deezer as a Mochy **source module**: songs play from your own Deezer account (ARL cookie) in
MP3 128, MP3 320 or FLAC, whichever your plan and the track allow.

It is written against Mochy's real module contract, `:modules:api` (`SourceModule`,
`ModuleFields`, `MODULE_API_VERSION = 3`), the same way the built-in `:modules:jiosaavn` and
`:modules:monochrome` are: plain Kotlin, no Android, no HTTP library. Every request goes through
`ModuleHost.http` (Mochy's own client, proxy and DNS settings), the ARL lives in
`ModuleHost.storage`, and decrypted files in `ModuleHost.folder`.

> **Status:** the module's 25 unit tests pass against a fake Deezer. With `docs/mochy-app.patch`
> applied, the Mochy app (GeneMusic `3071023` and mochy-music `fda4661`) builds into an arm64 debug
> APK and its module tests pass. Not yet tried with a real Deezer account or on a phone:
> see [INSTALL.md](INSTALL.md) (Russian) and [docs/MOCHY_INTEGRATION.md](docs/MOCHY_INTEGRATION.md).

## Architecture

```
DeezerModule                  ← SourceModule + ModuleFields: ARL field, quality chip, account state
  ├── DeezerStreamProvider    ← the song flow: account → find (ISRC / search + TrackMatcher) → stream
  ├── DeezerApi               ← gw-light, media.deezer.com, api.deezer.com through ModuleHost.http
  ├── DeezerDecryptor         ← Blowfish CBC stripe decryption (javax.crypto)
  ├── DeezerCache             ← decrypted files in the module's folder, LRU, 500 MB cap
  └── models/
      └── DeezerModels.kt     ← kotlinx.serialization DTOs for the API responses
```

## How a song is played

```
1. Account: ARL cookie → gw-light.php?method=deezer.getUserData (api_token=null)
            → checkForm (API token), SESSION_ID (sid cookie), license_token, plan flags
            USER_ID 0 = Deezer answered as a guest → the ARL is marked expired

2. Find:    ISRC known → api.deezer.com/track/isrc:<ISRC>
            plus api.deezer.com/search → Mochy's TrackMatcher picks the same recording

3. Meta:    gw-light.php?method=song.getData {SNG_ID} → TRACK_TOKEN, sizes, FALLBACK

4. Stream:  POST media.deezer.com/v1/get_url
              { license_token, track_tokens: [...], formats: [BF_CBC_STRIPE/<best the chip and plan allow>] }
            → CDN URL, downloaded in Range pieces of ~9.4 MB (Mochy caps one response at 10 MB)

5. Decrypt: Blowfish CBC, 2048-byte chunks, every 3rd chunk encrypted
            Key = MD5(track_id) halves XOR "g4el58wc0zvf9na1"
            IV  = 00 01 02 03 04 05 06 07 (per chunk)

6. Hand-over: the plain file is saved in the module folder → SourceStream(file:///…, Progressive)
```

The module never plays Deezer's 30-second preview: a plan that can't get a full file gets a line
saying which call refused.

## Adding it to Mochy

```sh
./install.sh /path/to/GeneMusic      # copies the module to modules/deezer and applies docs/mochy-app.patch
```

Step by step (in Russian), and what was built and tested: [INSTALL.md](INSTALL.md). The patch adds
`include(":modules:deezer")`, the app dependency, `DeezerModule()` in `ModuleRegistry`'s built-in
list, a `ModuleUrlGuard` rule that lets a `file://` stream through only from that module's own
folder (`files/module_data/<id>`), and 6 tests of that rule. Then open Settings → Modules → Deezer,
paste the ARL, turn it on and drag it where you want it in the order.

## Getting an ARL Token

1. Log in to [deezer.com](https://www.deezer.com) in a desktop browser
2. DevTools (F12) → Application → Cookies → `www.deezer.com`
3. Copy the value of the `arl` cookie
4. Paste it into the **Deezer ARL** field on the module's page in Mochy

## Quality Tiers

| Chip     | Asks for (best first)       | Subscription needed |
|----------|-----------------------------|---------------------|
| FLAC     | FLAC → MP3 320 → MP3 128    | HiFi for FLAC       |
| MP3 320  | MP3 320 → MP3 128           | Premium for 320     |
| MP3 128  | MP3 128                     | a plan with full-track streaming |

Formats the account's plan flags (`web_lossless`/`mobile_lossless`, `web_hq`/`mobile_hq`) don't
allow are not requested at all. The player's label always shows the format that actually came.

## Tests

```sh
# from a Mochy checkout with this repo at modules/deezer
./gradlew :modules:deezer:test
```

The tests run the whole flow against a fake Deezer through a fake `ModuleHost` (sign-in, guest
ARL, plan limits, ISRC match, FALLBACK tracks, ranged download, CSRF retry, cache, sign-out) and
check the decryptor against an independent stripe encryption.
