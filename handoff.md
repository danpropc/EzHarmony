# EzHarmony (iOS & iPadOS Multiplatform Port) — Tài liệu Bàn giao (`handoff.md`)

> **Cập nhật lần cuối:** `2026-12-10`  
> **Tên ứng dụng:** `EzHarmony` (`PRODUCT_BUNDLE_IDENTIFIER = com.danpropc.ezharmony`)  
> **Repository chính thức:** https://github.com/danpropc/SimpMusicPort  
> **Bản phát hành mới nhất:** [`v2.7.0-ezharmony.1`](https://github.com/danpropc/SimpMusicPort/releases/tag/v2.7.0-ezharmony.1) (nhánh `dev`, commit `41bbad0`, đồng bộ từ upstream `v2.7.0`)  
> **Artifact iOS xuất ra:** `EzHarmony-iOS.ipa` (unsigned — tương thích AltStore / SideStore / Sideloadly / TrollStore / Feather / ESign)

> [!IMPORTANT]
> **QUY TẮC BẮT BUỘC CHO MỌI PHIÊN AI / TÀI KHOẢN TIẾP NHẬN:**  
> **Sau mỗi bản phát hành (tag / pre-release / release)**, AI **PHẢI cập nhật `handoff.md`** (phần tiêu đề đầu trang, bảng **Lịch sử phát hành**, mục **Kiến trúc kỹ thuật** nếu có thay đổi, và **Backlog**), rồi commit lên `dev` (dùng `[skip ci]` trong commit message nếu chỉ sửa `handoff.md`) để phiên/tài khoản AI tiếp theo có thể đọc và làm tiếp ngay mà không cần người dùng prompt lại ngữ cảnh.

---

## 1. Lịch sử phát hành & Trạng thái Build CI

| Phiên bản / Tag | Commit (`dev`) | Trạng thái CI (`macos-15`) | Tóm tắt thay đổi chính |
| :--- | :--- | :--- | :--- |
| **[`v2.7.0-ezharmony.1`](https://github.com/danpropc/SimpMusicPort/releases/tag/v2.7.0-ezharmony.1)** | `41bbad0` | Đang build ([Run #48557164376](https://github.com/danpropc/SimpMusicPort/actions/runs/48557164376)) | Đổi thương hiệu sang **EzHarmony** (`com.danpropc.ezharmony`, `EzHarmony-iOS.ipa`) & **danpropc**, đổi AppIcon 1024×1024 mới, mặc định lời bài hát & giao diện **Apple Music** trên iOS (hiệu ứng spring + blur Skiko sạch + dấu `• • •` nhạc dạo), tách 2 giao diện **iPad Split-View** & **iPhone**, sửa lỗi không tự động chuyển bài tiếp theo (`sameItem()` ObjC equality + `startStatusMonitor`), thêm workflow tự đồng bộ upstream `upstream-sync.yml`. |
| **[`v2.7.0-ios-beta.2`](https://github.com/danpropc/SimpMusicPort/releases/tag/v2.7.0-ios-beta.2)** | `c826c0b` | **SUCCESS** ✅ ([Run #48376692180](https://github.com/danpropc/SimpMusicPort/actions/runs/48376692180)) | Sửa lỗi phát bài không ra tiếng trên iOS: trích xuất & ưu tiên luồng âm thanh **HLS VOD chuẩn Apple (`itag 234` 128kbps AAC-LC ADTS / `233` 48kbps HE-AAC)** từ `VISIONOS`/`IOS` `hlsManifestUrl` thay vì đưa `ftypdash` (`itag 140`/`139`) trực tiếp cho `AVPlayer`; thêm `startStatusMonitor()` bắt lỗi `AVPlayerItemStatusFailed` ngay cả khi `time == 0`; lọc bỏ cache `ftypdash` cũ và sửa race huỷ 3 lần `loadJob`. |
| **[`v2.7.0-ios-beta.1`](https://github.com/danpropc/SimpMusicPort/releases/tag/v2.7.0-ios-beta.1)** | `0f1f73c` | **SUCCESS** ✅ ([Run #48224914305](https://github.com/danpropc/SimpMusicPort/actions/runs/48224914305)) | Sửa văng app khi mở Cài đặt & Đăng nhập (bind `LibrarySyncRepository` no-op trong `Loader.ios.kt`, ẩn nhóm sync Android/Desktop trên iOS); triển khai đăng nhập YouTube Music / Spotify / Discord bằng `WKWebView` thật (`Cookies.ios.kt` + `-framework WebKit`); tích hợp bản sửa `STREAM_RESOLUTION_FAILED` (`9ea224e`). |
| *Base Port (`dev`)* | `9ea224e` / `586ba1e` | **SUCCESS** ✅ ([Run #48100184006](https://github.com/danpropc/SimpMusicPort/actions/runs/48100184006)) | Sửa `STREAM_RESOLUTION_FAILED` khi chưa đăng nhập (tự lấy `visitorData` từ mảng lồng `sw.js_data` / `/youtubei/v1/visitor_id`, không gửi `"visitorData": ""`, không dừng trước `Extractor`); tối ưu link Release LTO `-Xllvm-lto-passes=default<O1>`. |

---

## 2. Hướng dẫn Tiếp nhận nhanh cho Phiên AI mới

1. Kết nối trực tiếp GitHub repo **`danpropc/SimpMusicPort`** vào Workspace dự án (để VM có sẵn quyền `git push` và `gh` CLI).
2. Nhánh làm việc chính cho bản port iOS là **`dev`** (nhánh `main` hiện vẫn ở mốc cũ `1ef76b1` — chỉ merge sang `main` khi người dùng yêu cầu).
3. Prompt mẫu để tiếp tục không cần giải thích lại:
   > *"Đọc kỹ `handoff.md` ở gốc repo `danpropc/SimpMusicPort`, kiểm tra `git log -n 5 origin/dev`, sau đó làm yêu cầu sau: [...]. Nhớ cập nhật `handoff.md` sau khi phát hành."*

### Lưu ý môi trường máy ảo Linux (Cloud Devbox ~8 GB RAM)
- **KHÔNG sửa `gradle.properties`** (file này đặt `-Xmx10240m` dành cho runner CI `macos-15` 14 GB RAM). Khi chạy Gradle cục bộ trên máy ảo Linux 8 GB RAM, luôn truyền cờ CLI:
  ```bash
  ./gradlew :kotlinYtmusicScraper:jvmTest :composeApp:compileKotlinJvm \
    :kotlinYtmusicScraper:compileKotlinIosArm64 :data:compileKotlinIosArm64 :composeApp:compileKotlinIosArm64 \
    -Dorg.gradle.jvmargs="-Xmx4096m -XX:+UseG1GC" \
    -Dkotlin.daemon.jvmargs="-Xmx2048m" \
    -Dkotlin.native.jvmArgs="-Xmx4096m" \
    --no-configuration-cache
  ```
- **Chống lỗi HTTP 429 Maven Central / JitPack trên máy ảo:** Nếu gặp 429 từ `repo.maven.apache.org` hoặc `plugins.gradle.org/m2` chặn fallback sang `jitpack.io`, tạo `~/.gradle/init.d/maven-mirror.init.gradle.kts` (nằm ngoài repo) chuyển hướng `repo.maven.apache.org/maven2` sang `https://maven-central.storage-download.googleapis.com/maven2/` và loại bỏ `plugins.gradle.org/m2` khỏi `dependencyResolutionManagement.repositories` trong `settingsEvaluated`.

---

## 3. Kiến trúc Kỹ thuật Hiện tại

### 3.1. Monorepo, Xcode App (`iosApp`) & Thương hiệu EzHarmony
- **Monorepo độc lập**: `core/` đã gộp trực tiếp vào repo (không có `.gitmodules`). Toàn bộ module chia sẻ đều có target `iosArm64` & `iosSimulatorArm64`.
- **Static Framework `ComposeApp`** (`composeApp/build.gradle.kts`): `isStatic = true`, `-Xdisable-phases=DevirtualizationAnalysis,Devirtualization,EscapeAnalysis`, `-Xllvm-lto-passes=default<O1>`, `-lsqlite3`.
- **Thông tin ứng dụng iOS**:
  - `iosApp/Configuration/Config.xcconfig`: `PRODUCT_NAME=EzHarmony`, `PRODUCT_BUNDLE_IDENTIFIER=com.danpropc.ezharmony`, `MARKETING_VERSION=2.7.0`, `CURRENT_PROJECT_VERSION=64`.
  - `iosApp/iosApp/Info.plist`: `CFBundleDisplayName=EzHarmony`, `UIBackgroundModes=[audio, fetch]`, URL schemes `ezharmony`, `simpmusic`, `wordbyword`.
  - `iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon.png`: Icon 1024×1024 RGB không alpha mới (đồng bộ cùng `composeApp/src/commonMain/composeResources/drawable/app_icon.png` và `circle_app_icon.png`).
  - `iosApp/iosApp.xcodeproj/project.pbxproj`: Liên kết đầy đủ system frameworks gồm `AVFoundation`, `AVFAudio`, `MediaPlayer`, `CoreMedia`, `WebKit`, `CoreImage`, `CoreGraphics`, `CoreText`, `QuartzCore`, `Metal`, `Security`, `CFNetwork`, `-lsqlite3`, `-lcompression`, `-lc++`, `-lz`, `-lbz2`.
- **Overlay thương hiệu (`scripts/apply-ezharmony-branding.sh`)**:
  - Script chạy lại được (idempotent), áp tên **EzHarmony** & tác giả/repo **danpropc** (`https://github.com/danpropc/SimpMusicPort`) lên `app_name.xml`, toàn bộ `values*/strings.xml`, `SettingScreen.kt`, `CreditScreen.kt`, `EndOfPage.kt`, `ReviewDialog.kt`, `UnofficialBuildScreen.kt`, `ListeningReceipt.kt`, `Ytmusic.kt` (update checker), `UpdateRepositoryImpl.kt`, `DiscordRpc.kt`, `kizzy/DiscordRPC.kt`.
  - **Cố tình giữ nguyên:** `LICENSE` (GNU GPL v3.0 — bắt buộc theo giấy phép), package Kotlin nội bộ `com.maxrave.*`, và các dependency JitPack (`com.github.maxrave-dev:PipePipeExtractor`, `BravePipeExtractor`) để biên dịch Gradle không hỏng và quá trình tự đồng bộ upstream từ `maxrave-dev/simpmusic` không xung đột.

### 3.2. Trình phát nhạc iOS (`AVQueuePlayer`), Trích xuất Stream & Sửa lỗi phát
1. **Trích xuất Stream tương thích `AVFoundation`** (`Extractor.ios.kt`, `YouTube.kt`, `StreamRepositoryImpl.kt`, `StreamFormatSupport.ios.kt`):
   - **Bài học cốt lõi trên iOS:** Luồng adaptive MP4 rời của YouTube (`itag 140`/`139`/`141`) có cấu trúc `ftypdash` (`stsz.sample_count=0`, `mvex` + `sidx` + `moof`/`mdat`) — **`AVPlayer` / `AVURLAsset` không giải mã được `ftypdash` rời qua HTTP**.
   - **Giải pháp đang chạy ổn định:**
     - `Extractor.ios.kt` luôn chạy **`VISIONOS 1.04` và `IOS 20.10.4` trước tiên (kể cả khi đã đăng nhập)** để lấy `hlsManifestUrl`, sau đó phân tích trực tiếp `#EXT-X-MEDIA:TYPE=AUDIO` ra **HLS VOD âm thanh thuần ADTS-AAC (`itag 234` 128kbps AAC-LC, `itag 233` 48kbps HE-AAC)** và giữ Master HLS (`itag 96`) cho chế độ video.
     - Tầng dự phòng khi không có HLS: `ANDROID_REEL`, `WEB_REMIX` (khi đăng nhập), `ANDROID_VR`, `TVHTML5` (`tv_samsung` / `tv_simply` giải mã qua `FaradayCipherEngine`/QuickJS trên luồng `NSThread` 32 MB + fallback `api.pipepipe.dev/decoder/decode`) lấy MP4 không phân mảnh **`itag 22`/`18` (`ftypmp42`)**.
     - `YouTube.kt` tổng hợp `235`/`234`/`233` với `width = null` (`isAudio = true`) và `96` (`isAudio = false`). `StreamRepositoryImpl.kt` (khi `preferAvFoundationFormats() == true`) chọn theo thứ tự: `235`/`234`/`233` → `96` → `22`/`18`.
     - `CommonRepositoryImpl.kt` / `YouTube.kt` / `Ytmusic.kt` tự lấy & lưu `visitorData` ẩn danh (hỗ trợ cấu trúc mảng lồng `sw.js_data` mới và `/youtubei/v1/visitor_id`), tuyệt đối không gửi `"visitorData": ""`.
2. **Engine `IosAvMediaPlayer.kt` & `IosMediaSessionManager.kt`**:
   - Hai deck `AVQueuePlayer` (`deckA`, `deckB`) hỗ trợ gapless (`insertItem`) và crossfade equal-power, tốc độ phát `0.25x..4.0x`, `AVAudioSessionCategoryPlayback` chạy nền + Lock Screen / Dynamic Island / AirPods.
   - **Giám sát trạng thái & Tự động chuyển bài (`sameItem` + `startStatusMonitor`)**:
     - Dùng `sameItem(a, b)` (`a == b` → ObjC `isEqual:`) thay cho `===` để không bỏ lỡ `AVPlayerItemDidPlayToEndTimeNotification` và gapless advance qua cầu Kotlin/Native ObjC.
     - `startStatusMonitor()` chạy mỗi 200ms trên Main thread để bắt ngay `AVPlayerItemStatusFailed`, `AVPlayerStatusFailed`, timeout 20s, gapless advance và trường hợp `AVQueuePlayer` tự pop item hết bài (vì `addPeriodicTimeObserverForInterval` không bao giờ chạy khi `time == 0`).
     - Step 4 của `resolvePlayable()` chỉ tái sử dụng cache `.m3u8` hoặc `itag=18`/`22` (tự động bỏ qua cache `ftypdash` cũ). `prepare()`/`play()` không huỷ `loadJob` đang chạy.

### 3.3. Đăng nhập `WKWebView` & Cài đặt trên iOS
- `core/data/src/iosMain/kotlin/com/maxrave/data/di/loader/Loader.ios.kt`: Đăng ký `UnsupportedLibrarySyncRepository` (no-op) cho `LibrarySyncRepository` để `SettingsViewModel` (dùng chung cho cả `SettingScreen` và `LogInScreen`) không bao giờ crash Koin `NoDefinitionFoundException`.
- `composeApp/src/iosMain/kotlin/com/maxrave/simpmusic/expect/ui/Cookies.ios.kt`: `UIKitView` bọc `WKWebView` thật với Safari User-Agent, snapshot toàn bộ `WKHTTPCookieStore` (kể cả `HttpOnly` cookie như `SID`, `__Secure-3PSID`) cho YouTube Music / Spotify, và script trích xuất token qua `WKScriptMessageHandler` cho Discord.

### 3.4. Giao diện Apple Music Lyrics & Tối ưu Riêng cho iPad / iPhone
- **Mặc định trên iOS** (`DataStoreManagerImpl.kt`, `LyricsFlowBackground.kt`, `SettingsViewModel.kt`): `NOW_PLAYING_STYLE_APPLE_MUSIC`, `LYRICS_STYLE_APPLE_MUSIC`, `LIQUID_GLASS = TRUE`, `ANIMATED_LYRICS_BACKGROUND = TRUE`.
- **Lời bài hát Apple Music** (`AppleMusicLyricsLines.kt`, `LyricsView.kt`):
  - Dùng `BlurredEdgeTreatment.Rectangle` trên iOS (tránh rách cạnh Skiko), phóng nhẹ kiểu lò xo `1.032f` trên dòng đang hát, chữ chạy sáng từng từ + nâng ký tự, dấu 3 chấm `• • •` cho nhạc dạo đầu và giang tấu dài trên cả `RICH_SYNCED` & `LINE_SYNCED`.
  - Hỗ trợ `LocalAppleMusicLyricsScale` (iPad Split `1.20f` ~34sp, iPad Portrait `1.12f` ~31sp, iPhone `1.0f` 28sp).
- **Tách riêng giao diện iPad & iPhone** (`App.kt`, `NowPlayingContentAppleMusic.kt`, `AppleMusicShared.kt`, `AppleMusicLyricsView.kt`, `AppleMusicQueueView.kt`):
  - **iPad (`>= 600dp`)**: `AppNavigationRail` bên trái + capsule `MiniPlayer` nổi. Khi mở Now Playing sẽ mở toàn màn hình (`useSideNowPlayingPanel = isTabletLandscape && getPlatform() != Platform.iOS`). Trên iPad ngang (`>= 760dp`), chế độ **Lyrics** / **Queue** hiển thị **Split View 2 cột** (`AppleMusicIpadLayout`: trái 43% bìa đĩa + điều khiển cố định, phải 57% lời bài hát hoặc hàng chờ toàn chiều cao).
  - **iPhone (`< 600dp`)**: Thanh điều hướng gấp gọn Liquid Glass + MiniPlayer tích hợp (`useFoldingBar`), bố cục dọc Apple Music chuẩn với khoảng đệm Dynamic Island/status bar và khôi phục đầy đủ thanh tua/nút phát/âm lượng (`getPlatform() != Platform.Desktop`).

### 3.5. CI/CD & Tự động đồng bộ Upstream
- `.github/workflows/ios-ipa.yml`: Tự động build `EzHarmony-iOS.ipa` trên `macos-15` khi push lên `main`/`dev`, `workflow_dispatch`, hoặc tag `v*` (tự đính kèm `.ipa` vào GitHub Release).
- `.github/workflows/upstream-sync.yml` + `.github/upstream-release.txt`:
  - Chạy mỗi **6 giờ** (hoặc chạy tay `workflow_dispatch`) kiểm tra `https://api.github.com/repos/maxrave-dev/simpmusic/releases/latest`.
  - Khi có bản phát hành mới: tự động `git merge`, bảo vệ cây iOS & icon, chạy `scripts/apply-ezharmony-branding.sh`, nâng `MARKETING_VERSION`/`CURRENT_PROJECT_VERSION`, cập nhật tự động `handoff.md`, kiểm tra biên dịch `iosArm64` + `jvmTest`.
  - Nếu biên dịch xanh: đẩy lên `dev`, tạo tag `<upstream_tag>-ios.1` + Pre-release và chạy ngay job `macos-15` build + đính kèm `EzHarmony-iOS.ipa`. Nếu có xung đột/lỗi biên dịch: đẩy nhánh `sync/upstream-<tag>` và tự mở GitHub Issue báo chi tiết.

---

## 4. Lệnh Build & Kiểm tra nhanh

```bash
# 1. Unit test + biên dịch JVM & Kotlin/Native iOS (chạy được trên Linux 8GB RAM)
./gradlew :kotlinYtmusicScraper:jvmTest :composeApp:compileKotlinJvm \
  :kotlinYtmusicScraper:compileKotlinIosArm64 :data:compileKotlinIosArm64 :composeApp:compileKotlinIosArm64 \
  -Dorg.gradle.jvmargs="-Xmx4096m -XX:+UseG1GC" \
  -Dkotlin.daemon.jvmargs="-Xmx2048m" \
  -Dkotlin.native.jvmArgs="-Xmx4096m" \
  --no-configuration-cache

# 2. Áp lại toàn bộ thương hiệu EzHarmony / danpropc sau khi sửa chuỗi hoặc merge upstream
./scripts/apply-ezharmony-branding.sh

# 3. (Trên macOS) Build & kiểm định unsigned EzHarmony-iOS.ipa
./scripts/build-ios-ipa.sh dist/EzHarmony-iOS.ipa
```

---

## 5. Hạng mục có thể phát triển tiếp (Backlog)

1. **Tải nhạc Offline thực tế trên iOS (`DownloadHandler` & `CacheRepository`)**:
   - Thay bản no-op trong `Loader.ios.kt` bằng `IosDownloadHandlerImpl` tải file M4A/MP4 (hoặc HLS `AVAssetDownloadURLSession`) lưu vào `NSDocumentDirectory/Downloads/` và cập nhật Room DB.
2. **Picture-in-Picture (PiP) cho Video nhạc trên iOS**:
   - Tích hợp `AVPictureInPictureController(playerLayer:)` vào `MediaPlayerView.ios.kt`.
3. **Nhận diện bài hát xung quanh trên iOS (`SongRecognition.ios.kt`)**:
   - Bọc `AVAudioEngine` hoặc `ShazamKit` (`SHManagedSession`).
4. **Đồng bộ nhánh `dev` sang `main`**:
   - Khi người dùng xác nhận bản `v2.7.0-ezharmony.1` chạy ổn định trên iPad & iPhone thật, có thể fast-forward `dev` sang `main`.
