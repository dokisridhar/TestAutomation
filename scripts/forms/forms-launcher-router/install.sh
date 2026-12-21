#!/usr/bin/env bash
# Builds ~/Applications/Forms Launcher Router.app (macOS). Afterwards set it as the handler for jnlps links:
#   Firefox: Settings > Applications > jnlps > Use other... > this app
#   Chrome / system default: see scripts/forms/forms-launcher-router/README.md
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP="$HOME/Applications/Forms Launcher Router.app"
mkdir -p "$HOME/Applications"
rm -rf "$APP"
osacompile -o "$APP" "$DIR/router.applescript"
PLIST="$APP/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Add :CFBundleIdentifier string local.forms.launcherrouter" "$PLIST" 2>/dev/null || true
/usr/libexec/PlistBuddy -c "Add :CFBundleURLTypes array" \
  -c "Add :CFBundleURLTypes:0 dict" -c "Add :CFBundleURLTypes:0:CFBundleURLName string JNLP" \
  -c "Add :CFBundleURLTypes:0:CFBundleURLSchemes array" \
  -c "Add :CFBundleURLTypes:0:CFBundleURLSchemes:0 string jnlps" \
  -c "Add :CFBundleURLTypes:0:CFBundleURLSchemes:1 string jnlp" "$PLIST"
codesign --force --deep -s - "$APP"
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$APP"
echo "Installed: $APP"
