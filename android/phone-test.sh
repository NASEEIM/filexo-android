#!/usr/bin/env bash
# فحص على جوال تجريبي: الفتح، ومشاركة ملف من تطبيق آخر، وزر الرجوع. يقرأ المكتوب على الشاشة فعلاً
set -eu
API=$1; A=com.filexo.app; mkdir -p shots
text() { adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true; adb exec-out cat /sdcard/ui.xml 2>/dev/null | grep -oE '(text|content-desc)="[^"]+"' | cut -d'"' -f2 || true; }
see() { # ينتظر ظهور نص على الشاشة
  local t=""
  for _ in $(seq 20); do t=$(text); if grep -qE "$2" <<< "$t"; then echo "OK $1"; adb exec-out screencap -p > "shots/$1.png"; return; fi; sleep 3; done
  echo "MISSING on screen: $1 ($2)"; echo "$t" | head -40; adb exec-out screencap -p > "shots/$1-failed.png"; adb shell dumpsys activity exit-info $A | grep -E "timestamp|reason|description" | head -12; adb logcat -d | grep -E "FATAL|E AndroidRuntime|FILEXO|filexo|ActivityTaskManager|lowmemorykiller|libc *:" | grep -vE "chromium|ResourcesManager|_for_attestation" | tail -45 | cut -c1-260; exit 1
}
[ "$API" -lt 36 ] || { adb shell svc wifi disable; adb shell svc data enable; sleep 8; } # واي فاي المحاكي لا يعمل هنا
# بعد الإقلاع تعيد خدمات قوقل تشغيل نفسها، ويقفل النظام معها أي تطبيق مفتوح. ننتظر حتى تثبت
last=""; same=0; for _ in $(seq 40); do now=$(adb shell pidof com.google.android.gms.persistent || true); if [ -n "$now" ] && [ "$now" = "$last" ]; then same=$((same+1)); else same=0; fi; last=$now; [ $same -ge 12 ] && break; sleep 5; done; echo "phone settled"
adb install -r app-debug.apk; adb logcat -c || true
adb shell am start -W -n $A/.MainActivity
adb shell dumpsys package com.google.android.webview | grep -m1 versionName || true
if [ "$API" -le 30 ]; then see old-engine "out of date"; exit 0; fi
tap() { local b; adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; b=$(adb exec-out cat /sdcard/ui.xml | grep -oE "(text|content-desc)=\"$1\"[^>]*bounds=\"[^\"]+\"" | tail -1 | grep -oE '[0-9]+' | tail -4 | tr '\n' ' '); set -- $b; adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); }
if [ "$API" -ge 36 ]; then
  sleep 15; adb shell ping -c1 -W3 8.8.8.8 | tail -2 || true; adb shell ping -c1 -W3 github.com | head -2 || true
  adb shell dumpsys connectivity | grep -E "NetworkAgentInfo|Active default" | cut -c1-220 | head -5; adb logcat -d -s FILEXO:W | tail -3
fi
adb shell am force-stop $A; adb logcat -c; adb shell am start -W -n $A/.MainActivity --es try 1; sleep 12; adb logcat -d -s FILEXO | grep TRY
adb shell content query --uri content://media/external/images/media --projection _display_name:relative_path:is_pending | head; adb shell find /sdcard/Download /sdcard/Pictures -name "*" -type f | head; adb shell am force-stop $A; adb shell am start -W -n $A/.MainActivity --es to updates; sleep 14; text | head -12
adb shell am force-stop $A; adb shell am start -W -n $A/.MainActivity
# الدخول إلزامي، فنفحص ما قبله
see home "^Create account$"
tap "App language"; see languages "^(Deutsch|Español|Français)$"
got() { for _ in $(seq 20); do if adb logcat -d -s FILEXO | grep -qE "$2"; then echo "OK $1"; return; fi; sleep 3; done; echo "MISSING in log: $1"; adb logcat -d -s FILEXO | tail; exit 1; }
printf '%%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 300 400]>>endobj\ntrailer<</Root 1 0 R>>\n' > lecture.pdf
adb push lecture.pdf /sdcard/Download/lecture.pdf
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/lecture.pdf > /dev/null || true
sleep 6
ID=$(adb shell content query --uri content://media/external/file --projection _id:_display_name | tr -d '\r' | grep lecture | sed -E 's/.*_id=([0-9]+).*/\1/' | tail -1)
test -n "$ID"
send() { adb shell am start -W -n $A/.MainActivity -a "android.intent.action.$1" -t application/pdf $2 --grant-read-uri-permission | grep -vE "^$" | tail -6; }
U=content://media/external/file/$ID
adb logcat -c; send VIEW "-d $U"; got opened-while-running "handed to the page"
adb shell input keyevent BACK; sleep 2 # يرجع للتطبيق الذي جاء منه الملف
adb shell am force-stop $A; adb logcat -c; send VIEW "-d $U"; got opened-cold "handed to the page"
# «am» لا يمرر إذن القراءة مع المشاركة كما تفعل التطبيقات، فنتأكد من وصولها فقط
adb shell am force-stop $A; adb logcat -c; send SEND "--eu android.intent.extra.STREAM $U"; got share-arrives "handed to the page|not readable"
adb logcat -d -s FILEXO:W | tail -5
# ينقطع النت ثم يرجع وحده
adb shell am force-stop $A; adb shell cmd connectivity airplane-mode enable; sleep 5
adb shell pm clear $A > /dev/null; sleep 5; adb shell am start -W -n $A/.MainActivity > /dev/null; see offline "No internet"
adb shell cmd connectivity airplane-mode disable; see online-again "^Create account$"
# نسخة قديمة تعرف أن هناك أحدث منها، وتنزلها، ويطلب النظام التثبيت
adb uninstall $A > /dev/null; adb install old.apk; adb shell am start -W -n $A/.MainActivity > /dev/null
see update-notice "New app version"; tap "Update now"
see update-install "unknown apps|allowed to install|Do you want to (update|install)|update this app"
