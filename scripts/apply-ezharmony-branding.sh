#!/usr/bin/env bash
# apply-ezharmony-branding.sh — Idempotent branding overlay for EzHarmony (danpropc).
# Re-applied automatically by `.github/workflows/upstream-sync.yml` after every upstream sync
# from https://github.com/maxrave-dev/simpmusic so app name, icon, URLs, and author credits
# remain EzHarmony / danpropc without renaming internal Kotlin packages or breaking Gradle deps.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

python3 - <<'PY'
import glob, os, re

def replace_in_file(path, replacements):
    if not os.path.exists(path):
        return
    with open(path, "r", encoding="utf-8") as f:
        text = f.read()
    updated = text
    for old, new in replacements:
        updated = updated.replace(old, new)
    if updated != text:
        with open(path, "w", encoding="utf-8") as f:
            f.write(updated)
        print(f"Branded: {path}")

# 1. App name XMLs
replace_in_file("composeApp/src/commonMain/composeResources/values/app_name.xml", [
    (">SimpMusic<", ">EzHarmony<"),
])
replace_in_file("androidApp/src/main/res/values/app_name.xml", [
    (">SimpMusic<", ">EzHarmony<"),
])
replace_in_file("androidApp/src/debug/res/values/app_name.xml", [
    (">SimpMusic Dev<", ">EzHarmony Dev<"),
])

# 2. All localized strings.xml files: rebrand user-facing app name & author credit to EzHarmony / danpropc.
# Order matters: replace "SimpMusic" FIRST, then replace upstream URLs with "github.com/danpropc/SimpMusicPort"
# so "SimpMusicPort" is never mangled into "EzHarmonyPort"!
for xml_path in sorted(glob.glob("composeApp/src/commonMain/composeResources/values*/strings.xml")):
    with open(xml_path, "r", encoding="utf-8") as f:
        text = f.read()
    updated = text
    # Replace author string value
    updated = re.sub(
        r'(<string name="maxrave_dev"[^>]*>)[^<]*(</string>)',
        r'\1danpropc\2',
        updated,
    )
    # 1) Replace personal names & handles
    for old, new in [
        ("Tuan Minh Nguyen Duc (maxrave-dev)", "danpropc"),
        ("Nguyên Đức Tuấn Minh (maxrave-dev)", "danpropc"),
        ("Nguyễn Đức Tuấn Minh (maxrave-dev)", "danpropc"),
        ("maxrave-dev", "danpropc"),
        ("@maxrave_dev", "@danpropc"),
    ]:
        updated = updated.replace(old, new)
    # 2) Protect existing danpropc/SimpMusicPort links, replace SimpMusic -> EzHarmony, then restore repo URL
    updated = updated.replace("danpropc/SimpMusicPort", "__REPO_PLACEHOLDER__")
    updated = updated.replace("SimpMusic", "EzHarmony")
    updated = updated.replace("https://github.com/danpropc/EzHarmony", "https://github.com/danpropc/SimpMusicPort")
    updated = updated.replace("https://www.simpmusic.org/tools", "https://github.com/danpropc/SimpMusicPort")
    updated = updated.replace("https://www.simpmusic.org", "https://github.com/danpropc/SimpMusicPort")
    updated = updated.replace("https://simpmusic.org", "https://github.com/danpropc/SimpMusicPort")
    updated = updated.replace("simpmusic.org", "github.com/danpropc/SimpMusicPort")
    updated = updated.replace("__REPO_PLACEHOLDER__", "danpropc/SimpMusicPort")
    if updated != text:
        with open(xml_path, "w", encoding="utf-8") as f:
            f.write(updated)

print("Updated localized strings.xml files cleanly.")

# 3. Kotlin UI / update / RPC files (user-facing strings & URLs only; never touch package names or Maven coords)
replace_in_file("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/SettingScreen.kt", [
    ('"SimpMusic GitHub Release"', '"EzHarmony GitHub Release"'),
    ('"https://www.simpmusic.org/tools"', '"https://github.com/danpropc/SimpMusicPort"'),
    ("https://github.com/maxrave-dev/SimpMusic", "https://github.com/danpropc/SimpMusicPort"),
    ("https://github.com/maxrave-dev", "https://github.com/danpropc"),
])

replace_in_file("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/EndOfPage.kt", [
    ('\\nmaxrave-dev', '\\ndanpropc'),
])

replace_in_file("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/ReviewDialog.kt", [
    ("https://github.com/maxrave-dev/SimpMusic", "https://github.com/danpropc/SimpMusicPort"),
    ("https://www.producthunt.com/products/simpmusic", "https://github.com/danpropc/SimpMusicPort"),
    ("https://buymeacoffee.com/maxrave", "https://github.com/danpropc/SimpMusicPort"),
    ("https://x.com/maxrave_dev", "https://github.com/danpropc"),
    ('append("@maxrave_dev")', 'append("danpropc")'),
    ('append(" ProductHunt")', 'append(" GitHub")'),
])

replace_in_file("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/UnofficialBuildScreen.kt", [
    ("https://simpmusic.org/download", "https://github.com/danpropc/SimpMusicPort/releases"),
])

replace_in_file("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/analytics/ListeningReceipt.kt", [
    ('"simpmusic.org"', '"EzHarmony"'),
])

replace_in_file("composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/App.kt", [
    ("https://simpmusic.org/download", "https://github.com/danpropc/SimpMusicPort/releases"),
])

replace_in_file("core/service/kotlinYtmusicScraper/src/commonMain/kotlin/com/maxrave/kotlinytmusicscraper/Ytmusic.kt", [
    ("https://api.github.com/repos/maxrave-dev/SimpMusic/releases/latest", "https://api.github.com/repos/danpropc/SimpMusicPort/releases/latest"),
])

replace_in_file("core/data/src/commonMain/kotlin/com/maxrave/data/repository/UpdateRepositoryImpl.kt", [
    ("https://github.com/maxrave-dev/SimpMusic/blob/dev/fastlane/metadata/android/en-US/changelogs/$${latestVersion.versionCode}.txt", "https://github.com/danpropc/SimpMusicPort/releases"),
])

replace_in_file("core/service/discord/src/commonMain/kotlin/org/simpmusic/discord/DiscordRpc.kt", [
    ('"Visit SimpMusic" to "https://github.com/maxrave-dev/SimpMusic"', '"Visit EzHarmony" to "https://github.com/danpropc/SimpMusicPort"'),
])

replace_in_file("core/service/kizzy/src/commonMain/kotlin/com/my/kizzy/DiscordRPC.kt", [
    ('"Visit SimpMusic" to "https://github.com/maxrave-dev/SimpMusic"', '"Visit EzHarmony" to "https://github.com/danpropc/SimpMusicPort"'),
])

replace_in_file("iosApp/Configuration/Config.xcconfig", [
    ("PRODUCT_NAME=SimpMusic", "PRODUCT_NAME=EzHarmony"),
    ("PRODUCT_BUNDLE_IDENTIFIER=com.maxrave.simpmusic", "PRODUCT_BUNDLE_IDENTIFIER=com.danpropc.ezharmony"),
])

replace_in_file("iosApp/iosApp/Info.plist", [
    ("<string>SimpMusic</string>", "<string>EzHarmony</string>"),
    ("com.maxrave.simpmusic.deeplink", "com.danpropc.ezharmony.deeplink"),
])

replace_in_file("scripts/build-ios-ipa.sh", [
    ('APP_NAME="SimpMusic"', 'APP_NAME="EzHarmony"'),
    ('dist/SimpMusic-iOS.ipa', 'dist/EzHarmony-iOS.ipa'),
    ('dist/SimpMusic.ipa', 'dist/EzHarmony.ipa'),
])
PY
