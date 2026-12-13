# TG Media Player

An Android music player for the audio files posted in your own Telegram channels.

Telegram's built-in shuffle only picks from the posts it has loaded, which are the newest ones.
TG Media Player reads each channel's **entire history once**, from the very first post to the newest,
and saves every track in a local database. Shuffle then really draws from everything. New posts
are added automatically.

## Get the app

Every change pushed to `main` is built by GitHub Actions. Download the newest APK from
**Releases → Latest build → `TGMediaPlayer.apk`** and open it on your phone
(allow "install unknown apps" for your browser or file manager when asked).
All builds are signed with the same key, so a new APK installs over the old one and keeps your data.

## First launch

1. Go to <https://my.telegram.org> → **API development tools**, create an app (any name), and copy
   `api_id` and `api_hash`. Telegram requires every third-party client to have these.
2. Enter them in the app. They are stored only on your phone and are never in this repository.
3. Sign in with your phone number, the code Telegram sends you, and your 2FA password if you have one.
4. Open **Channels → Add** and pick the channels that hold your music. The first scan shows progress
   and can be left running; if the app is closed it continues where it stopped.

## Stage 1 features

- Sign-in by phone number, code and two-step verification password
- Pick any channels or groups (private ones included), shown together as one library
- Full history scan with progress. Indexes both music posts and audio files sent as documents
  (mp3, flac, m4a, ogg, opus, wav…). New and deleted posts are picked up live, and anything posted
  while the app was closed is found at the next start
- Library list with instant search by title, artist or file name, and a filter per channel
- **True shuffle** across the whole library, a single channel, or the current search results
- Background playback with the media notification, lock screen, Bluetooth and headset controls
- Now playing screen with album cover, seek bar, shuffle and repeat (all / one)
- Streaming: tracks play while downloading. Played tracks are cached up to a limit you choose
  (default 2 GB), and the least recently played are removed first

## How it works

- **TDLib** (Telegram's official client library), via
  [`tdl-coroutines`](https://github.com/g000sha256/tdl-coroutines), signs in as you and reads your channels.
- **Room** stores the track index (`TrackEntity`, `ChannelEntity`). The scan uses
  `searchChatMessages` with audio and document filters and saves its position after every page.
- **Media3 / ExoPlayer** plays tracks through `TelegramDataSource`, which asks TDLib to download from
  the position the player needs and reads the bytes as they arrive. TDLib's `optimizeStorage` keeps
  the cache under the limit.

## Build locally

Open the folder in Android Studio, or run `./gradlew assembleDebug` with JDK 17 and the Android SDK.

## Roadmap

Next stages: playlists and favorites, smart shuffle, queue editing, pinning tracks for offline,
sleep timer, equalizer, themes (AMOLED, accent colors), lyrics from captions, stats, Android Auto,
widget, app lock.
