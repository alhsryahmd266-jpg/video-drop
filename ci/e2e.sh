#!/usr/bin/env bash
LOG=ci_e2e.log; : > $LOG
redact(){ sed -E 's/(ghp|gho|ghs|github_pat)_[A-Za-z0-9_]+/***/g'; }
adb install -r app/build/outputs/apk/debug/app-debug.apk | tee -a $LOG
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk | tee -a $LOG
adb shell run-as app.videodrop mkdir -p files
adb shell "run-as app.videodrop sh -c 'cat > files/test.mp4'" < test.mp4
echo "android $(adb shell getprop ro.build.version.release)" | tee -a $LOG
if [ -z "${TEST_TOKEN:-}" ]; then echo "SKIP: no TEST_TOKEN" | tee -a $LOG; exit 0; fi
adb logcat -c
fail=0
for t in step1_addAccountThroughButtons step2_persistedAndUploads38MB step3_videoWithCompression step4_stopButtonStopsUpload; do
  echo "== $t" | tee -a $LOG
  adb shell am force-stop app.videodrop
  out=$(adb shell am instrument -w -e token "$TEST_TOKEN" -e class app.videodrop.E2ETest#$t app.videodrop.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | redact)
  echo "$out" | head -25 | tee -a $LOG
  echo "$out" | grep -q "OK (1 test)" || fail=1
done
echo "== logcat" | tee -a $LOG
adb logcat -d -s E2E:* AndroidRuntime:E | redact | tail -50 | tee -a $LOG
exit $fail
