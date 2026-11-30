# Deezer Module for Mochy Music

Full-quality Deezer streaming with Blowfish CBC DRM decryption.

## What This Does

Bridges Deezer's private API into Mochy's `StreamProvider` system, enabling Deezer
as a first-class audio source alongside YouTube Music (InnerTube), JioSaavn, Apple Music, etc.

Tracks are served decrypted in MP3 128/320 or FLAC depending on your Deezer subscription tier.

## Architecture

```
DeezerModule                  ← MochyModule entry point, lifecycle, ARL storage
  ├── DeezerApi               ← Ktor HTTP client talking to gw-light + media.deezer.com
  ├── DeezerStreamProvider    ← StreamProvider implementation (search, details, stream)
  ├── DeezerDecryptor         ← Blowfish CBC stripe decryption (javax.crypto)
  ├── DeezerCache             ← Disk LRU cache for decrypted audio (500 MB cap)
  └── models/
      └── DeezerModels.kt     ← kotlinx.serialization DTOs for all API responses
```

## DRM Bypass Flow

```
1. Auth:    ARL cookie → gw-light.php?method=deezer.getUserData
                        → api_token + license_token

2. Meta:    gw-light.php?method=song.getData  {SNG_ID: xxx}
                        → TRACK_TOKEN, MD5_ORIGIN, duration, art, etc.

3. Stream:  POST media.deezer.com/v1/get_url
              { license_token, track_tokens: [...], formats: [BF_CBC_STRIPE/MP3_320] }
                        → CDN URL (encrypted stream)

4. Decrypt: Blowfish CBC, 2048-byte chunks, every 3rd chunk encrypted
            Key = MD5(track_id) XOR "g4el58wc0zvf9na1"
            IV  = \x00\x01\x02\x03\x04\x05\x06\x07
```

## Integration Steps

### 1. Add to `settings.gradle.kts`

```kotlin
include(":modules:deezer")
```

### 2. Add dependency in `app/build.gradle.kts`

```kotlin
dependencies {
    implementation(project(":modules:deezer"))
}
```

### 3. Register in your module/provider registry

Wherever Mochy registers its built-in modules (likely in `di/` or the Application class):

```kotlin
val deezerModule = DeezerModule()
deezerModule.onCreate(applicationContext)

// Register the stream provider
providerRegistry.register(deezerModule.streamProvider)
```

### 4. Settings UI for ARL token

Add a text field in settings for the user to paste their ARL:

```kotlin
// In your settings screen composable
var arlInput by remember { mutableStateOf("") }

OutlinedTextField(
    value = arlInput,
    onValueChange = { arlInput = it },
    label = { Text("Deezer ARL Token") },
    singleLine = true
)

Button(onClick = {
    scope.launch {
        try {
            deezerModule.setArl(context, arlInput)
            // show success snackbar
        } catch (e: DeezerAuthException) {
            // show error snackbar
        }
    }
}) {
    Text("Connect Deezer")
}
```

## Getting an ARL Token

1. Log in to [deezer.com](https://www.deezer.com) in a browser
2. DevTools (F12) → Application → Cookies → `www.deezer.com`
3. Copy the value of the `arl` cookie (192-char hex string)
4. Paste in Mochy settings

## Quality Tiers

| Format   | Bitrate    | Subscription Required |
|----------|------------|----------------------|
| MP3_128  | 128 kbps   | Free                 |
| MP3_320  | 320 kbps   | Premium              |
| FLAC     | 1411 kbps  | HiFi                 |
