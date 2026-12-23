adb shell settings put global hide_error_dialogs 1
adb logcat -G 8M
adb logcat -c
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w vn.quettailieu.test/androidx.test.runner.AndroidJUnitRunner | tee ket-qua/test.log
adb pull /sdcard/Android/data/vn.quettailieu/files/shots ket-qua/ || true
adb logcat -d | grep -E "QTL|FATAL|AndroidRuntime|CameraX|Camera2Cam|ImageCapture|EmulatedCamera|cameraserver" | tail -400 > ket-qua/logcat.txt || true
grep -q "^OK" ket-qua/test.log
