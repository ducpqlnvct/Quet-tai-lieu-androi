adb logcat -c
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w vn.quettailieu.test/androidx.test.runner.AndroidJUnitRunner | tee ket-qua/test.log
adb pull /sdcard/Android/data/vn.quettailieu/files/shots ket-qua/ || true
adb logcat -d -t 3000 | grep -E "QTL|AndroidRuntime|FATAL|quettailieu" > ket-qua/logcat.txt || true
grep -q "^OK" ket-qua/test.log
