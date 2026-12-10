#!/usr/bin/env bash
# build-ios-ipa.sh — Build & package an unsigned SimpMusic iOS .ipa for sideloading
# (AltStore / SideStore / Sideloadly / TrollStore / Feather / ESign).
#
# Pipeline:
#   1. Run `xcodebuild` for scheme `iosApp`, configuration `Release`, SDK `iphoneos`
#      (arm64) with code signing completely disabled:
#        CODE_SIGN_IDENTITY=""
#        CODE_SIGNING_REQUIRED=NO
#        CODE_SIGNING_ALLOWED=NO
#      During the "Compile Kotlin Framework" phase, Gradle links the static
#      `ComposeApp.framework` and syncs Compose Multiplatform resources into
#      `SimpMusic.app/compose-resources/`.
#   2. Stage `SimpMusic.app` under `Payload/SimpMusic.app` and compress `Payload/`
#      into `SimpMusic-iOS.ipa` (plus `SimpMusic.ipa` alongside it when using the
#      default output directory).
#   3. Inspect and verify the resulting `.ipa` archive structure to guarantee that
#      `Payload/SimpMusic.app/Info.plist`, the Mach-O arm64 executable
#      `Payload/SimpMusic.app/SimpMusic`, and `Payload/SimpMusic.app/compose-resources/`
#      are all present and valid.
#
# Usage:
#   ./scripts/build-ios-ipa.sh [options] [output-ipa]
#
# Options:
#   -o, --output <path>       Output .ipa file path (default: dist/EzHarmony-iOS.ipa;
#                             also writes dist/EzHarmony.ipa when using default)
#   --derived-data <dir>      Xcode DerivedData path (default: iosApp/build/DerivedData)
#   --clean                   Clean Xcode build products before compiling
#   --package-app <app-dir>   Skip xcodebuild and package + verify an existing .app bundle
#   --verify-only <ipa-path>  Only inspect & validate an existing .ipa file
#   -h, --help                Show this help message
#
# Requirements (for full build):
#   macOS host with Xcode 15+ (`xcodebuild`), JDK 17/21 (`JAVA_HOME`), `zip`, `unzip`.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

SCHEME="iosApp"
CONFIGURATION="Release"
SDK="iphoneos"
ARCH="arm64"
APP_NAME="EzHarmony"

DEFAULT_OUT_IPA="$REPO_ROOT/dist/EzHarmony-iOS.ipa"
ALIAS_OUT_IPA="$REPO_ROOT/dist/EzHarmony.ipa"
OUT_IPA=""
CUSTOM_OUTPUT=0
DERIVED_DATA_DIR="$REPO_ROOT/iosApp/build/DerivedData"
DO_CLEAN=0
PACKAGE_ONLY_APP=""
VERIFY_ONLY_IPA=""

usage() {
  sed -n '2,34p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

log()  { printf '\033[1;34m[build-ios-ipa]\033[0m %s\n' "$*"; }
ok()   { printf '\033[1;32m  [OK]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[WARN]\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31m[FAIL]\033[0m %s\n' "$*" >&2; exit 1; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    -o|--output)
      [[ $# -ge 2 ]] || die "Missing value for $1"
      OUT_IPA="$2"
      CUSTOM_OUTPUT=1
      shift 2
      ;;
    --derived-data)
      [[ $# -ge 2 ]] || die "Missing value for $1"
      DERIVED_DATA_DIR="$2"
      shift 2
      ;;
    --clean)
      DO_CLEAN=1
      shift
      ;;
    --package-app)
      [[ $# -ge 2 ]] || die "Missing value for $1"
      PACKAGE_ONLY_APP="$2"
      shift 2
      ;;
    --verify-only)
      [[ $# -ge 2 ]] || die "Missing value for $1"
      VERIFY_ONLY_IPA="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    -*)
      die "Unknown option: $1 (run with --help for usage)"
      ;;
    *)
      if [[ -z "$OUT_IPA" ]]; then
        OUT_IPA="$1"
        CUSTOM_OUTPUT=1
        shift
      else
        die "Unexpected positional argument: $1"
      fi
      ;;
  esac
done

if [[ -z "$OUT_IPA" ]]; then
  OUT_IPA="$DEFAULT_OUT_IPA"
fi

# Resolve relative paths to absolute paths so `cd` inside subshells never breaks them.
resolve_abs_path() {
  local target="$1"
  local dir base
  dir="$(dirname "$target")"
  base="$(basename "$target")"
  mkdir -p "$dir"
  printf '%s/%s\n' "$(cd "$dir" && pwd)" "$base"
}

sha256_file() {
  local f="$1"
  if command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$f" | awk '{print $1}'
  elif command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$f" | awk '{print $1}'
  else
    echo "unavailable"
  fi
}

# ------------------------------------------------------------------------------
# Step 3 — Inspect & validate .ipa internal structure
# ------------------------------------------------------------------------------
verify_ipa() {
  local ipa_file="$1"
  [[ -f "$ipa_file" ]] || die "IPA file does not exist: $ipa_file"

  command -v unzip >/dev/null 2>&1 || die "'unzip' is required to inspect .ipa archives."

  log "Step 3/3: Inspecting internal structure of $(basename "$ipa_file") ..."

  local tmp_inspect
  tmp_inspect="$(mktemp -d "${TMPDIR:-/tmp}/simpmusic-ipa-verify.XXXXXX")"

  local entries_file="$tmp_inspect/entries.txt"
  if command -v zipinfo >/dev/null 2>&1; then
    zipinfo -1 "$ipa_file" > "$entries_file"
  else
    unzip -Z1 "$ipa_file" > "$entries_file"
  fi

  local total_entries
  total_entries="$(wc -l < "$entries_file" | tr -d ' ')"
  [[ "$total_entries" -gt 0 ]] || { rm -rf "$tmp_inspect"; die "Archive is empty: $ipa_file"; }

  # 1. Verify top-level Payload/SimpMusic.app/ layout
  grep -qx "Payload/${APP_NAME}.app/" "$entries_file" \
    || grep -q "^Payload/${APP_NAME}\.app/" "$entries_file" \
    || { rm -rf "$tmp_inspect"; die "Missing Payload/${APP_NAME}.app/ root inside $ipa_file"; }

  if grep -q "^Payload/Payload/" "$entries_file"; then
    rm -rf "$tmp_inspect"
    die "Invalid nested Payload/Payload/ directory detected inside $ipa_file"
  fi
  ok "Bundle root: Payload/${APP_NAME}.app/ ($total_entries archive entries)"

  # 2. Verify Info.plist presence & metadata
  local plist_rel="Payload/${APP_NAME}.app/Info.plist"
  grep -qx "$plist_rel" "$entries_file" \
    || { rm -rf "$tmp_inspect"; die "Missing $plist_rel inside $ipa_file"; }

  unzip -qq "$ipa_file" "$plist_rel" -d "$tmp_inspect"
  local extracted_plist="$tmp_inspect/$plist_rel"
  [[ -s "$extracted_plist" ]] || { rm -rf "$tmp_inspect"; die "$plist_rel is empty (0 bytes)"; }

  if command -v plutil >/dev/null 2>&1; then
    plutil -lint "$extracted_plist" >/dev/null \
      || { rm -rf "$tmp_inspect"; die "plutil validation failed on $plist_rel"; }
    local xml_plist="$tmp_inspect/Info.xml.plist"
    plutil -convert xml1 -o "$xml_plist" "$extracted_plist"
    extracted_plist="$xml_plist"
  fi

  # Check binary plist magic ("bplist00") or XML plist keys
  local plist_head
  plist_head="$(head -c 8 "$extracted_plist" 2>/dev/null || true)"
  if [[ "$plist_head" != "bplist00" ]]; then
    grep -q "<key>CFBundleExecutable</key>" "$extracted_plist" \
      || { rm -rf "$tmp_inspect"; die "$plist_rel missing CFBundleExecutable key"; }
    grep -q "<string>${APP_NAME}</string>" "$extracted_plist" \
      || { rm -rf "$tmp_inspect"; die "$plist_rel CFBundleExecutable does not match ${APP_NAME}"; }
    grep -q "<key>UIBackgroundModes</key>" "$extracted_plist" \
      || { rm -rf "$tmp_inspect"; die "$plist_rel missing UIBackgroundModes (background audio)"; }
    grep -q "<string>audio</string>" "$extracted_plist" \
      || { rm -rf "$tmp_inspect"; die "$plist_rel UIBackgroundModes does not include 'audio'"; }
  fi
  local plist_bytes
  plist_bytes="$(wc -c < "$tmp_inspect/$plist_rel" | tr -d ' ')"
  ok "Info.plist verified: $plist_rel (${plist_bytes} bytes, CFBundleExecutable=${APP_NAME}, UIBackgroundModes=audio)"

  # 3. Verify main executable binary (Payload/SimpMusic.app/SimpMusic)
  local bin_rel="Payload/${APP_NAME}.app/${APP_NAME}"
  grep -qx "$bin_rel" "$entries_file" \
    || { rm -rf "$tmp_inspect"; die "Missing executable binary $bin_rel inside $ipa_file"; }

  unzip -qq "$ipa_file" "$bin_rel" -d "$tmp_inspect"
  local extracted_bin="$tmp_inspect/$bin_rel"
  [[ -s "$extracted_bin" ]] || { rm -rf "$tmp_inspect"; die "Executable binary $bin_rel is empty (0 bytes)"; }
  [[ -x "$extracted_bin" ]] || { rm -rf "$tmp_inspect"; die "Executable binary $bin_rel lacks +x permission in zip"; }

  # Verify 64-bit Mach-O magic (MH_MAGIC_64 = 0xfeedfacf -> little-endian bytes cf fa ed fe,
  # or universal FAT_MAGIC = ca fe ba be)
  local magic_hex
  magic_hex="$(od -An -tx1 -N4 "$extracted_bin" | tr -d ' \n')"
  case "$magic_hex" in
    cffaedfe|cafebabe|cafebabf)
      ;;
    *)
      rm -rf "$tmp_inspect"
      die "$bin_rel is not a valid 64-bit Mach-O binary (magic=0x${magic_hex})"
      ;;
  esac

  local arch_desc="Mach-O 64-bit (magic=0x${magic_hex})"
  if command -v lipo >/dev/null 2>&1; then
    arch_desc="archs: $(lipo -archs "$extracted_bin" 2>/dev/null || echo arm64)"
  elif command -v file >/dev/null 2>&1; then
    arch_desc="$(file -b "$extracted_bin")"
  fi
  local bin_size_h
  bin_size_h="$(du -h "$extracted_bin" | awk '{print $1}')"
  ok "Executable verified: $bin_rel (${bin_size_h}, +x, ${arch_desc})"

  if grep -q "^Payload/${APP_NAME}\.app/_CodeSignature/" "$entries_file"; then
    warn "Found _CodeSignature/ inside archive (expected unsigned bundle)"
  else
    ok "Unsigned state verified: no _CodeSignature/ directory in bundle"
  fi

  # 4. Verify Compose Multiplatform resources (Payload/SimpMusic.app/compose-resources/)
  local compose_res_prefix="Payload/${APP_NAME}.app/compose-resources/"
  local compose_res_count
  compose_res_count="$(grep -c "^${compose_res_prefix}" "$entries_file" || true)"
  if [[ "$compose_res_count" -eq 0 ]]; then
    rm -rf "$tmp_inspect"
    die "Missing Compose Multiplatform resources under ${compose_res_prefix} inside $ipa_file"
  fi

  local cvr_count drawable_count font_count
  cvr_count="$(grep -c "^${compose_res_prefix}.*\.cvr$" "$entries_file" || true)"
  drawable_count="$(grep -c "^${compose_res_prefix}.*/drawable/" "$entries_file" || true)"
  font_count="$(grep -c "^${compose_res_prefix}.*/font/" "$entries_file" || true)"

  [[ "$cvr_count" -gt 0 ]] \
    || { rm -rf "$tmp_inspect"; die "Compose string resources (.cvr) missing under ${compose_res_prefix}"; }

  grep -q "^${compose_res_prefix}.*aboutlibraries\.json$" "$entries_file" \
    || warn "aboutlibraries.json not found under ${compose_res_prefix} (run ./gradlew exportLibraryDefinitions)"

  ok "Compose resources verified: ${compose_res_count} entries (${cvr_count} .cvr tables, ${drawable_count} drawables, ${font_count} fonts)"

  rm -rf "$tmp_inspect"

  local ipa_size_h ipa_sha
  ipa_size_h="$(du -h "$ipa_file" | awk '{print $1}')"
  ipa_sha="$(sha256_file "$ipa_file")"

  echo ""
  echo "======================================================================"
  echo "  Unsigned iOS IPA Ready for Sideloading"
  echo "======================================================================"
  echo "  File     : $ipa_file"
  if [[ "$CUSTOM_OUTPUT" -eq 0 && -f "$ALIAS_OUT_IPA" && "$ipa_file" != "$ALIAS_OUT_IPA" ]]; then
    echo "  Alias    : $ALIAS_OUT_IPA"
  fi
  echo "  Size     : $ipa_size_h"
  echo "  SHA-256  : $ipa_sha"
  echo "  Bundle   : Payload/${APP_NAME}.app (unsigned, Release, ${SDK}/${ARCH})"
  echo "  Resources: ${compose_res_count} Compose resource entries"
  echo "======================================================================"
}

# ------------------------------------------------------------------------------
# Step 2 — Stage Payload/SimpMusic.app & compress into .ipa
# ------------------------------------------------------------------------------
package_app_to_ipa() {
  local app_dir="$1"
  local out_ipa_abs="$2"

  [[ -d "$app_dir" ]] || die "Built .app bundle not found at: $app_dir"
  [[ -f "$app_dir/Info.plist" ]] || die "Missing Info.plist inside: $app_dir"
  [[ -f "$app_dir/$APP_NAME" ]] || die "Missing executable $APP_NAME inside: $app_dir"

  command -v zip >/dev/null 2>&1 || die "'zip' is required to create .ipa archives."

  log "Step 2/3: Packaging $(basename "$app_dir") -> Payload/ -> $(basename "$out_ipa_abs") ..."

  local stage_dir
  stage_dir="$(mktemp -d "${TMPDIR:-/tmp}/simpmusic-ipa-stage.XXXXXX")"
  mkdir -p "$stage_dir/Payload"

  if command -v ditto >/dev/null 2>&1; then
    ditto --norsrc "$app_dir" "$stage_dir/Payload/${APP_NAME}.app"
  else
    cp -a "$app_dir" "$stage_dir/Payload/${APP_NAME}.app"
  fi

  # Guarantee unsigned state & executable bit for sideloaders (AltStore / SideStore / Sideloadly / TrollStore)
  rm -rf "$stage_dir/Payload/${APP_NAME}.app/_CodeSignature" \
         "$stage_dir/Payload/${APP_NAME}.app/embedded.mobileprovision"
  chmod +x "$stage_dir/Payload/${APP_NAME}.app/${APP_NAME}"
  find "$stage_dir/Payload" -name ".DS_Store" -delete 2>/dev/null || true

  rm -f "$out_ipa_abs"
  (
    cd "$stage_dir"
    COPYFILE_DISABLE=1 zip -qry -X "$out_ipa_abs" Payload -x "*.DS_Store" -x "__MACOSX/*"
  )

  rm -rf "$stage_dir"

  # When using the default output path (`dist/EzHarmony-iOS.ipa`), also provide
  # `dist/EzHarmony.ipa` right next to it so tools/scripts expecting either name work.
  if [[ "$CUSTOM_OUTPUT" -eq 0 && "$out_ipa_abs" != "$ALIAS_OUT_IPA" ]]; then
    cp -f "$out_ipa_abs" "$ALIAS_OUT_IPA"
  fi
}

# ------------------------------------------------------------------------------
# Mode A: --verify-only <ipa>
# ------------------------------------------------------------------------------
if [[ -n "$VERIFY_ONLY_IPA" ]]; then
  verify_ipa "$VERIFY_ONLY_IPA"
  exit 0
fi

OUT_IPA_ABS="$(resolve_abs_path "$OUT_IPA")"

# ------------------------------------------------------------------------------
# Mode B: --package-app <SimpMusic.app> (package & verify existing .app bundle)
# ------------------------------------------------------------------------------
if [[ -n "$PACKAGE_ONLY_APP" ]]; then
  package_app_to_ipa "$PACKAGE_ONLY_APP" "$OUT_IPA_ABS"
  verify_ipa "$OUT_IPA_ABS"
  exit 0
fi

# ------------------------------------------------------------------------------
# Mode C: Full macOS Xcode Release build -> Payload/ -> .ipa -> Verify
# ------------------------------------------------------------------------------
if [[ "$(uname -s)" != "Darwin" ]]; then
  die "Building ${APP_NAME}.app requires macOS with Xcode ('xcodebuild'). Current OS: $(uname -s). Run this script on macOS or trigger '.github/workflows/ios-ipa.yml' on a macos-latest runner."
fi

export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"

command -v xcodebuild >/dev/null 2>&1 \
  || die "'xcodebuild' not found. Install Xcode from the App Store and run: sudo xcode-select -s /Applications/Xcode.app/Contents/Developer"

command -v java >/dev/null 2>&1 \
  || die "'java' (JDK 17 or 21) not found on PATH. Install Temurin/Microsoft OpenJDK 21 and set JAVA_HOME."

log "Xcode version: $(xcodebuild -version | tr '\n' ' ')"
chmod +x "$REPO_ROOT/gradlew"

# Ensure Gradle inside xcodebuild's sanitized shell can locate the Android SDK
# when multiplatform modules also apply the Android library plugin.
LOCAL_PROPS="$REPO_ROOT/local.properties"
if [[ ! -f "$LOCAL_PROPS" ]] || ! grep -q "^sdk\.dir=" "$LOCAL_PROPS" 2>/dev/null; then
  DETECTED_SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
  if [[ -d "$DETECTED_SDK" ]]; then
    touch "$LOCAL_PROPS"
    printf '\nsdk.dir=%s\n' "$DETECTED_SDK" >> "$LOCAL_PROPS"
  fi
fi

# Ensure AboutLibraries metadata exists before Compose bundles composeResources/files/
ABOUT_LIBS_JSON="$REPO_ROOT/composeApp/src/commonMain/composeResources/files/aboutlibraries.json"
if [[ ! -s "$ABOUT_LIBS_JSON" ]]; then
  log "Generating composeResources/files/aboutlibraries.json via Gradle..."
  (cd "$REPO_ROOT" && ./gradlew exportLibraryDefinitions --no-configuration-cache)
fi

DERIVED_DATA_ABS="$(resolve_abs_path "$DERIVED_DATA_DIR")"
if [[ "$DO_CLEAN" -eq 1 ]]; then
  log "Cleaning previous DerivedData at $DERIVED_DATA_ABS ..."
  rm -rf "$DERIVED_DATA_ABS"
fi

XCODE_ACTIONS=(build)
if [[ "$DO_CLEAN" -eq 1 ]]; then
  XCODE_ACTIONS=(clean build)
fi

log "Step 1/3: Compiling scheme '$SCHEME' ($CONFIGURATION, SDK $SDK, arch $ARCH, unsigned) ..."
xcodebuild \
  -project "$REPO_ROOT/iosApp/iosApp.xcodeproj" \
  -scheme "$SCHEME" \
  -configuration "$CONFIGURATION" \
  -sdk "$SDK" \
  -arch "$ARCH" \
  -derivedDataPath "$DERIVED_DATA_ABS" \
  CODE_SIGN_IDENTITY="" \
  CODE_SIGNING_REQUIRED=NO \
  CODE_SIGNING_ALLOWED=NO \
  AD_HOC_CODE_SIGNING_ALLOWED=NO \
  ENABLE_USER_SCRIPT_SANDBOXING=NO \
  "${XCODE_ACTIONS[@]}"

BUILT_APP="$DERIVED_DATA_ABS/Build/Products/${CONFIGURATION}-${SDK}/${APP_NAME}.app"
[[ -d "$BUILT_APP" ]] || die "Expected app bundle was not produced at: $BUILT_APP"

# Safety net: if OVERRIDE_KOTLIN_BUILD_IDE_SUPPORTED=YES skipped Compose's sync task,
# assemble and populate `SimpMusic.app/compose-resources` explicitly from Gradle.
if [[ ! -d "$BUILT_APP/compose-resources" ]] || [[ -z "$(ls -A "$BUILT_APP/compose-resources" 2>/dev/null || true)" ]]; then
  warn "compose-resources/ was not synced during xcodebuild; syncing explicitly via Gradle..."
  (cd "$REPO_ROOT" && ./gradlew :composeApp:assembleIosArm64MainResources --no-configuration-cache)
  ASSEMBLED_RES_DIR="$REPO_ROOT/composeApp/build/generated/compose/resourceGenerator/assembledResources/iosArm64Main"
  if [[ -d "$ASSEMBLED_RES_DIR" ]]; then
    mkdir -p "$BUILT_APP/compose-resources"
    cp -R "$ASSEMBLED_RES_DIR/." "$BUILT_APP/compose-resources/"
  else
    # Fallback for preparedResources layout
    PREPARED_RES_DIR="$REPO_ROOT/composeApp/build/generated/compose/resourceGenerator/preparedResources/commonMain/composeResources"
    [[ -d "$PREPARED_RES_DIR" ]] || die "Could not locate assembled Compose resources in composeApp/build/generated/compose"
    mkdir -p "$BUILT_APP/compose-resources/composeResources/simpmusic.composeapp.generated.resources"
    cp -R "$PREPARED_RES_DIR/." "$BUILT_APP/compose-resources/composeResources/simpmusic.composeapp.generated.resources/"
  fi
fi

package_app_to_ipa "$BUILT_APP" "$OUT_IPA_ABS"
verify_ipa "$OUT_IPA_ABS"
