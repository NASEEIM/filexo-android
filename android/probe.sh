A=com.filexo.app
adb install -r app-debug.apk > /dev/null; adb shell am start -W -n $A/.MainActivity > /dev/null; sleep 15
printf '%%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\ntrailer<</Root 1 0 R>>\n' > lecture.pdf; adb push lecture.pdf /sdcard/Download/lecture.pdf > /dev/null
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/lecture.pdf > /dev/null; sleep 6
ID=$(adb shell content query --uri content://media/external/file --projection _id:_display_name | tr -d '\r' | grep lecture | sed -E 's/.*_id=([0-9]+).*/\1/' | tail -1)
run() { # الاسم، الانتظار بعد الإيقاف
  adb shell input keyevent BACK; sleep 2; adb shell am force-stop $A; sleep $2; adb logcat -b all -c || true; adb shell am start -W -n $A/.MainActivity -a android.intent.action.VIEW -t application/pdf -d content://media/external/file/$ID --grant-read-uri-permission > /dev/null; sleep 9
  T=$(adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity"); if grep -q $A <<< "$T"; then echo "RESULT $1 wait=$2 open"; else echo "RESULT $1 wait=$2 GONE"; adb logcat -d -b all | grep -E "filexo|FILEXO|FATAL|am_kill|am_proc_died|am_crash|lowmemorykiller|am_wtf|DEBUG  *:|WebViewFactory|am_low" | grep -vE "AppsFilter|libc|ResourcesManager|uiautomator" | cut -c1-230 | tail -75 | sed 's/^/LOG /'; fi; }
for i in $(seq 14); do run $i 0; run $i 4; done
