# SimpMusic Multiplatform (iOS Port) — Tài liệu Bàn giao (`handoff.md`)

> **Cập nhật lần cuối:** `2026-12-07`  
> **Repository chính thức:** https://github.com/danpropc/SimpMusicPort  
> **Nhánh đồng bộ:** `main` & `dev` (Monorepo tự chủ hoàn toàn — đã gộp `core/` trực tiếp vào repo, không phụ thuộc submodule ngoài)

---

## 1. Trạng thái hiện tại & Kết quả Build thực tế trên GitHub Actions

Toàn bộ dự án **SimpMusic** đã được port sang **iOS (`iosArm64` & `iosSimulatorArm64`)** bên cạnh **Android** và **Desktop (JVM)**, đồng thời đã đẩy đầy đủ 1.854+ file lên `danpropc/SimpMusicPort` và **biên dịch thành công 100% trên GitHub Actions** (cả iOS Unsigned `.ipa` trên `macos-15` lẫn Android Release `.apk` trên `ubuntu-latest`):

| Nền tảng / Workflow | GitHub Actions Run đã kiểm chứng | Kết quả | Artifact xuất ra |
| :--- | :--- | :--- | :--- |
| **iOS Unsigned IPA (`dev` — cấu hình LTO nhanh)** | [Run #47840768413](https://github.com/danpropc/SimpMusicPort/actions/runs/47840768413) | **SUCCESS** ✅ | `SimpMusic-iOS-ipa` (**32 MB**, `SHA-256: 7914822c4c12936d0b2635530dc7c60bf2e4c3febe962e022d2cb3b70456ef80`) |
| **iOS Unsigned IPA (`main` — cấu hình LTO chuẩn)** | [Run #47830297812](https://github.com/danpropc/SimpMusicPort/actions/runs/47830297812) | **SUCCESS** ✅ | `SimpMusic-iOS-ipa` (**33 MB**) |
| **Android Release APK (FOSS)** | [Run #47840768430](https://github.com/danpropc/SimpMusicPort/actions/runs/47840768430) | **SUCCESS** ✅ | `app-android-unsigned` |

### Kết quả kiểm định cấu trúc bên trong `SimpMusic-iOS.ipa` (trên runner `macos-15` / Xcode 16.4)
```text
[build-ios-ipa] Step 3/3: Inspecting internal structure of SimpMusic-iOS.ipa ...
  [OK] Bundle root: Payload/SimpMusic.app/ (153 archive entries)
  [OK] Info.plist verified: Payload/SimpMusic.app/Info.plist (2048 bytes, CFBundleExecutable=SimpMusic, UIBackgroundModes=audio)
  [OK] Executable verified: Payload/SimpMusic.app/SimpMusic (142M, +x, archs: arm64)
  [OK] Unsigned state verified: no _CodeSignature/ directory in bundle
  [OK] Compose resources verified: 148 entries (32 .cvr tables, 74 drawables, 5 fonts)
```
File `.ipa` chưa ký này tương thích trực tiếp với các công cụ sideload iOS: **AltStore, SideStore, Sideloadly, TrollStore, Feather, ESign**.

---

## 2. Cách mở tiếp dự án trên phiên Antigravity mới

1. Khi tạo cuộc trò chuyện Antigravity mới, **kết nối trực tiếp GitHub repository `danpropc/SimpMusicPort`** vào Workspace ngay từ đầu (để máy ảo mới tự clone `/home/antigravity/danpropc/SimpMusicPort` kèm quyền `git push` trực tiếp).
2. Gửi prompt khởi động mẫu sau cho Antigravity mới:
   > *"Hãy đọc kỹ file `handoff.md` ở thư mục gốc của repo `danpropc/SimpMusicPort` để nắm toàn bộ kiến trúc bản port iOS hiện tại, kiểm tra `git status` / `git log -n 5`, sau đó tiếp tục thực hiện yêu cầu sau: [...]"*

> **Mẹo chống lỗi Maven Central HTTP 429 trên máy ảo Linux mới:**  
> Nếu máy ảo mới gặp lỗi giới hạn tải `429 Too Many Requests` từ `repo.maven.apache.org`, tạo file `~/.gradle/init.d/maven-mirror.init.gradle.kts` chuyển hướng `https://repo.maven.apache.org/maven2` sang mirror Google GCS `https://maven-central.storage-download.googleapis.com/maven2/`.

---

## 3. Kiến trúc Kỹ thuật đã hoàn thành

### 3.1. Cấu trúc Monorepo, Gradle Targets & Vỏ ứng dụng `iosApp` (Giai đoạn 1)
- **Gộp Monorepo**: Thư mục `core/` (trước đây là git submodule `maxrave-dev/core`) đã được gộp thẳng vào cây Git chính (xóa `.gitmodules`), giúp clone/build trên CI và IDE hoạt động độc lập 100%.
- **Targets iOS (`iosArm64` & `iosSimulatorArm64`)**: Đã cấu hình trên toàn bộ các module chia sẻ (`:composeApp`, `:common`, `:domain`, `:data`, `:ktorExt`, `:kotlinYtmusicScraper`, `:spotify`, `:aiService`, `:autoEqService`, `:lyricsService`, `:kizzy`, `:discord`, `:listenTogether`, `:loginSync`, `:lastfm`, `:lastfm-empty`, `:crashlytics`, `:crashlytics-empty`).
- **Static Framework `ComposeApp`** (`composeApp/build.gradle.kts`):
  - Xuất framework tĩnh (`baseName = "ComposeApp"`, `isStatic = true`, `bundleId = "com.maxrave.simpmusic.ComposeApp"`).
  - Thêm cờ trình biên dịch `-Xdisable-phases=DevirtualizationAnalysis,Devirtualization,EscapeAnalysis` và `-Xllvm-lto-passes=default<O1>` kết hợp `org.gradle.jvmargs=-Xmx10240m -XX:+UseG1GC` trong `gradle.properties` để tránh lỗi `OutOfMemoryError` trong `DevirtualizationAnalysis$ConstraintGraphBuilder` khi liên kết Release.
- **Ứng dụng Xcode `iosApp/`**:
  - `iosApp/iosApp/iOSApp.swift` & `iosApp/iosApp/ContentView.swift`: Khởi tạo Koin + logger + deep link `onOpenURL` qua `MainViewControllerKt.doInitIosApp()` / `MainViewControllerKt.handleIncomingUrl(url:)` và nhúng `ComposeUIViewController` full-screen.
  - `iosApp/iosApp/Info.plist`: Khai báo `UIBackgroundModes = [audio, fetch]`, URL schemes (`simpmusic`, `wordbyword`), quyền Camera / Microphone / Photo Library / Local Network.
  - `iosApp/iosApp.xcodeproj/project.pbxproj` & `xcshareddata/xcschemes/iosApp.xcscheme`: Shared scheme `iosApp`, tắt `ENABLE_USER_SCRIPT_SANDBOXING = NO`, và truyền đầy đủ `OTHER_LDFLAGS` (`AVFoundation`, `AVFAudio`, `MediaPlayer`, `CoreMedia`, `CoreImage`, `CoreGraphics`, `CoreText`, `QuartzCore`, `Metal`, `Security`, `CFNetwork`, `-lsqlite3`, `-lcompression`, `-lc++`, `-lz`, `-lbz2`).
- **Các lớp `actual` cho iOS**:
  - Database Room (`MusicDatabase.ios.kt` với `BundledSQLiteDriver` trong `NSDocumentDirectory`), DataStore (`DataStoreManagerImpl.ios.kt`), Okio `FileSystem.SYSTEM` (`ExpectFileSystem.ios.kt`), CommonCrypto HMAC-SHA256/SHA1 (`Hmac.ios.kt`, `SpotifyTotp.ios.kt`), giải nén Brotli native qua `libcompression` (`BrotliEncoder.ios.kt`), và 33+ file `actual` UI/hệ thống trong `composeApp/src/iosMain/kotlin/com/maxrave/simpmusic/expect/`.

### 3.2. Trình phát nhạc thực tế, Màn hình khóa & Tầng mạng Darwin (Giai đoạn 2)
1. **Engine âm thanh/video `AVPlayer` & `AVQueuePlayer`** — `core/data/src/iosMain/kotlin/com/maxrave/data/mediaservice/ios/IosAvMediaPlayer.kt`:
   - Triển khai `MediaPlayerInterface` với **2 deck `AVQueuePlayer` (`deckA`, `deckB`)**.
   - Hỗ trợ đầy đủ: `play`, `pause`, `stop`, `seekTo(ms)`, `seekTo(index, ms)`, `seekBack`, `seekForward`, `seekToNext`, `seekToPrevious` (ngưỡng 3 giây quay về đầu bài), `shuffleOrder`, `repeatMode` (`OFF` / `ONE` / `ALL`), `volume` & `sleepFadeFactor`.
   - **Đổi tốc độ phát (`playbackParameters`)**: Hỗ trợ `0.25x..4.0x` giữ nguyên cao độ bằng `AVAudioTimePitchAlgorithmSpectral`.
   - **Gapless & Crossfade**: Chèn trước bài kế tiếp qua `AVQueuePlayer.insertItem(nextItem, afterItem = currentItem)` khi tắt crossfade (hoặc trong cùng album); trộn âm lượng equal-power cosine/sine giữa 2 deck khi bật crossfade. Tự động hủy cache URL lỗi HTTP 403 và lấy lại stream mới.
   - Phát luồng `activeAvPlayer: StateFlow<AVPlayer>` và `videoAspectRatio: StateFlow<Float?>` sang `composeApp/src/iosMain/kotlin/com/maxrave/simpmusic/expect/ui/MediaPlayerView.ios.kt` (`UIKitView` + `AVPlayerLayer` + `AVPlayerLooper` cho canvas + overlay phụ đề lời bài hát).
2. **`AVAudioSession` (`.playback`) + `MPNowPlayingInfoCenter` + `MPRemoteCommandCenter`** — `core/data/src/iosMain/kotlin/com/maxrave/data/mediaservice/ios/IosMediaSessionManager.kt`:
   - Kích hoạt `AVAudioSessionCategoryPlayback` + `AVAudioSessionModeDefault` để phát nhạc liên tục khi khóa màn hình hoặc thoát ra nền.
   - Tự động xử lý ngắt âm thanh cuộc gọi/Siri (`AVAudioSessionInterruptionNotification`, tự phát tiếp khi có cờ `ShouldResume`) và tự tạm dừng khi rút tai nghe/ngắt kết nối AirPods (`AVAudioSessionRouteChangeReasonOldDeviceUnavailable`).
   - Đồng bộ tên bài, nghệ sĩ, album, thời lượng, thời gian thực, tốc độ phát, vị trí queue và tải bất đồng bộ ảnh bìa (`MPMediaItemArtwork` kèm LRU cache) lên Lock Screen / Dynamic Island / Control Center.
   - Bắt đầy đủ lệnh điều khiển từ màn hình khóa và tai nghe: Play, Pause, Toggle Play/Pause, Stop, Next (`>>|`), Previous (`|<<`) và kéo thanh tiến trình (`changePlaybackPositionCommand`).
3. **Bộ điều phối dịch vụ phát nhạc & Koin DI**:
   - `core/data/src/iosMain/kotlin/com/maxrave/data/mediaservice/IosMediaPlayerHandlerImpl.kt`: Quản lý toàn bộ queue, radio tự động nạp thêm bài, SponsorBlock, lyrics, sleep timer, khôi phục hàng đợi, Last.fm scrobbling và Discord RPC.
   - `core/data/src/iosMain/kotlin/com/maxrave/data/mediaservice/ExpectMediaHandler.ios.kt` & `core/data/src/iosMain/kotlin/com/maxrave/data/di/loader/Loader.ios.kt`: Bind `IosAvMediaPlayer` trên `Dispatchers.Main` (single-writer cho AVFoundation) và `IosMediaPlayerHandlerImpl`.
   - `composeApp/src/iosMain/kotlin/com/maxrave/simpmusic/MainViewController.kt`: Theo dõi thông báo vòng đời nền/foreground của `UIApplication` để hạ tần suất tick UI xuống 1 Hz khi tắt màn hình (`AppOnScreen.set(false)`) và tự lưu tiến độ bài hát.
4. **Trích xuất Stream YouTube Music & Chọn Codec tương thích `AVPlayer`**:
   - `core/service/kotlinYtmusicScraper/src/iosMain/kotlin/com/maxrave/kotlinytmusicscraper/extractor/Extractor.ios.kt`: Trích xuất đa tầng từ InnerTube kèm `visitor_id` riêng theo từng client (`VISIONOS 1.04`, `IOS 20.10.4`, `ANDROID_REEL` `reel_item_watch`, `ANDROID_VR 1.65.10` lấy trực tiếp luồng MP4/AAC + HLS không mã hóa; tầng dự phòng `WEB_REMIX` khi đăng nhập & `TVHTML5` `tv_samsung` / `tv_simply` giải mã qua `FaradayCipherEngine` / QuickJS trên luồng `NSThread` stack 32 MB kết hợp fallback từ xa `api.pipepipe.dev/decoder/decode`).
   - `YouTube.kt`, `Ytmusic.kt` & `CommonRepositoryImpl.kt`: Tự động lấy và chuẩn hóa `visitorData` ẩn danh từ `sw.js_data` (hỗ trợ cấu trúc mảng lồng nhau mới) / `/youtubei/v1/visitor_id` ngay từ lần cài mới chưa đăng nhập (tránh gửi `"visitorData": ""` gây lỗi `LOGIN_REQUIRED` / `STREAM_RESOLUTION_FAILED`), đồng thời tổng hợp đầy đủ các `itag` MP4/AAC/HLS từ `Extractor` ngay cả khi `WEB_REMIX` trả SABR hoặc thiếu format.
   - `core/data/src/commonMain/kotlin/com/maxrave/data/repository/StreamRepositoryImpl.kt` & `StreamFormatSupport.ios.kt`: Trên iOS (`preferAvFoundationFormats() == true`), ánh xạ chất lượng âm thanh sang MP4/AAC gốc (`itag 141` 256k, `140` 128k, `139` 48k) hoặc HLS `.m3u8` (không chọn WebM/Opus vốn không được `AVPlayer` hỗ trợ) và bỏ tham số `&range=0-...` để `AVURLAsset` gửi HTTP `Range` byte-range (`206 Partial Content`) mượt khi tua.
5. **Tầng mạng `ktor-client-darwin` (`NSURLSession`)**:
   - `core/service/ktorExt/src/iosMain/kotlin/com/maxrave/ktorext/Engine.ios.kt` & `composeApp/src/iosMain/kotlin/com/maxrave/simpmusic/expect/PlatformHttpClient.ios.kt`: Toàn bộ request mạng trong `core/`, `:composeApp` và Coil `KtorNetworkFetcherFactory` trên iOS chạy qua engine `Darwin` (cho phép mạng di động, Low Data Mode và `waitsForConnectivity = true`).

### 3.3. Đóng gói Unsigned IPA & CI/CD
- `scripts/build-ios-ipa.sh`: Script tự động hóa 3 bước:
  1. Chạy `xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Release -sdk iphoneos -arch arm64` với `CODE_SIGN_IDENTITY=""`, `CODE_SIGNING_REQUIRED=NO`, `CODE_SIGNING_ALLOWED=NO`.
  2. Đóng gói `SimpMusic.app` vào `Payload/SimpMusic.app` và nén sạch thành `dist/SimpMusic-iOS.ipa` (kèm bản sao `dist/SimpMusic.ipa`).
  3. Giải nén kiểm tra `Payload/SimpMusic.app/Info.plist`, header Mach-O 64-bit `arm64` + quyền `+x` của binary `SimpMusic`, trạng thái không chứa `_CodeSignature/`, và toàn bộ tài nguyên `compose-resources/`.
- `.github/workflows/ios-ipa.yml`: Tự động build trên `macos-15` khi push lên `main` / `dev`, khi bấm `workflow_dispatch`, và tự đính kèm `SimpMusic-iOS.ipa` vào GitHub Release khi push tag `v*`.

---

## 4. Các lệnh Build & Kiểm tra thường dùng

```bash
# 1. Kiểm tra biên dịch Kotlin iOS (chạy được trên cả Linux & macOS)
./gradlew :composeApp:compileKotlinIosArm64 :composeApp:compileKotlinIosSimulatorArm64 --no-configuration-cache

# 2. Kiểm tra hồi quy Desktop / JVM
./gradlew :composeApp:compileKotlinJvm --no-configuration-cache

# 3. (Trên macOS) Biên dịch Release Xcode & xuất file unsigned SimpMusic-iOS.ipa + tự kiểm định cấu trúc
./scripts/build-ios-ipa.sh

# 4. Kiểm định lại một file .ipa bất kỳ (chạy được trên cả Linux & macOS)
./scripts/build-ios-ipa.sh --verify-only dist/SimpMusic-iOS.ipa
```

---

## 5. Danh sách hạng mục có thể phát triển tiếp (Backlog giai đoạn tiếp theo)

Các tính năng cốt lõi (UI Compose, DB Room, DataStore, Ktor Darwin, trích xuất YouTube Music, phát nhạc nền `AVQueuePlayer`, crossfade/gapless, tốc độ phát, Lock Screen / Control Center, video `AVPlayerLayer` và CI xuất `.ipa`) đều đã hoàn chỉnh. Nếu muốn mở rộng thêm cho iOS ở các phiên tới, có thể ưu tiên theo thứ tự sau:

1. **Tải nhạc Offline thực tế trên iOS (`DownloadHandler` & `CacheRepository`)**:
   - Hiện tại `Loader.ios.kt` đang gắn bản no-op cho `DownloadHandler` và `CacheRepository` (trong khi `IosAvMediaPlayer.kt` đã viết sẵn nhánh ưu tiên đọc đường dẫn file cục bộ từ `songRepository.getDownloadedVideoIdListFromListVideoIdAsFlow` / `downloadPath`).
   - Có thể triển khai `IosDownloadHandlerImpl` tải file MP4/M4A qua `ktor-client-darwin` lưu vào `NSDocumentDirectory/downloads/<videoId>.m4a` và cập nhật trạng thái vào Room DB để nghe offline hoàn toàn.
2. **Đăng nhập YouTube Music / Spotify / Discord bằng `WKWebView` trên iOS** *(đã triển khai)*:
   - `Cookies.ios.kt` đã bọc `WKWebView` qua `UIKitView` (User-Agent Safari, snapshot cookie từ `WKHTTPCookieStore` gồm cả HttpOnly cho YouTube Music / Spotify, script trích xuất token cho Discord) và liên kết `-framework WebKit` trong `project.pbxproj`; `Loader.ios.kt` đã đăng ký `LibrarySyncRepository` no-op để mở màn Cài đặt và Đăng nhập không bị lỗi Koin.
3. **Picture-in-Picture (PiP) cho Video nhạc trên iOS**:
   - Tích hợp `AVPictureInPictureController(playerLayer:)` vào `MediaPlayerView.ios.kt` khi `shouldPip == true`.
4. **Nhận diện bài hát xung quanh trên iOS (`SongRecognition.ios.kt`)**:
   - Bọc `AVAudioEngine` thu đoạn âm thanh ngắn từ microphone (quyền `NSMicrophoneUsageDescription` đã khai báo sẵn trong `Info.plist`) hoặc dùng `ShazamKit` (`SHManagedSession`).
5. **Đồng bộ nhánh `main` và `dev`**:
   - Nhánh `dev` hiện có thêm commit tối ưu tốc độ link Release (`586ba1e9` — giảm thời gian link Release bằng cách thêm `EscapeAnalysis` vào `-Xdisable-phases` và dùng `-Xllvm-lto-passes=default<O1>`). Có thể merge/fast-forward `dev` sang `main` để cả 2 nhánh dùng chung cấu hình nhanh nhất.
