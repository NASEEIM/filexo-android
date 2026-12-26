#!/usr/bin/env bash
# فحص سريع على جوال تجريبي: الفتح، ومشاركة ملف من تطبيق آخر، وزر الرجوع
set -eu
A=com.filexo.app; mkdir -p shots
shot() { adb exec-out screencap -p > "shots/$1.png"; }
alive() { adb shell pidof $A > /dev/null || { echo "app is not running at: $1"; adb logcat -d -b crash | tail -60; exit 1; }; }
adb install -r app-debug.apk
adb logcat -c || true
adb shell am start -W -n $A/.MainActivity; sleep 25; shot 1-home; alive home
printf '%%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 300 400]>>endobj\ntrailer<</Root 1 0 R>>\n' > lecture.pdf
adb push lecture.pdf /sdcard/Download/lecture.pdf
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/lecture.pdf || true
sleep 5
ID=$(adb shell content query --uri content://media/external/file --projection _id:_display_name | tr -d '\r' | grep lecture | sed -E 's/.*_id=([0-9]+).*/\1/' | tail -1)
echo "file id: $ID"; test -n "$ID"
adb shell am start -W -n $A/.MainActivity -a android.intent.action.SEND -t application/pdf --eu android.intent.extra.STREAM "content://media/external/file/$ID" --grant-read-uri-permission; sleep 10; shot 2-shared; alive shared
adb shell input keyevent BACK; sleep 4; shot 3-back; alive back
adb logcat -d | grep -iE "chromium.*(error|CONSOLE)|AndroidRuntime" | tail -20 || true
