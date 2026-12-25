#!/bin/bash
# Builds RcsTest.apk. Needs Go plus: apt install aapt apksigner zipalign dalvik-exchange libandroid-23-java
set -euo pipefail
cd "$(dirname "$0")"
SDK=/usr/lib/android-sdk/platforms/android-23/android.jar
OUT=build; rm -rf $OUT; mkdir -p $OUT/gen $OUT/cls $OUT/lib/arm64-v8a
(cd bridge && GOOS=android GOARCH=arm64 CGO_ENABLED=0 go build -mod=vendor -trimpath -ldflags "-s -w" -o ../$OUT/lib/arm64-v8a/libbridge.so .)
aapt package -f -m -J $OUT/gen -M app/AndroidManifest.xml -S app/res -I $SDK -F $OUT/app.apk
javac -nowarn -source 8 -target 8 -bootclasspath $SDK -d $OUT/cls $(find app/src $OUT/gen -name '*.java')
dalvik-exchange --dex --min-sdk-version=26 --output=$OUT/classes.dex $OUT/cls
(cd $OUT && aapt add app.apk classes.dex lib/arm64-v8a/libbridge.so >/dev/null)
zipalign -f -p 4 $OUT/app.apk $OUT/aligned.apk
[ -f test.keystore ] || keytool -genkeypair -keystore test.keystore -storepass android -keypass android -alias test \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=RCS Test" 2>/dev/null
apksigner sign --ks test.keystore --ks-pass pass:android --out RcsTest.apk $OUT/aligned.apk
apksigner verify --verbose RcsTest.apk | grep -E 'Verif'
