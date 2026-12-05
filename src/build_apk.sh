#!/usr/bin/env bash
# Сборка WeatherWall.apk без Gradle: aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner
set -e
PROJ=/home/z/my-project/weatherwall
TOOLS=/home/z/my-project/tools
SDK="$TOOLS/sdk"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-33/android.jar"
OUT=/home/z/my-project/download
BUILD="$PROJ/build"

export JAVA_HOME="$TOOLS/jdk21"
export PATH="$JAVA_HOME/bin:$PATH"

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$OUT"

echo "== 1/6 aapt2 compile resources =="
"$BT/aapt2" compile --dir "$PROJ/res" -o "$BUILD/res.zip"

echo "== 2/6 aapt2 link (base apk + R.java) =="
"$BT/aapt2" link -o "$BUILD/base.apk" \
  -I "$JAR" \
  --manifest "$PROJ/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 29 \
  --target-sdk-version 29 \
  --version-code 1 \
  --version-name "1.0" \
  "$BUILD/res.zip"

echo "== 3/6 javac compile =="
find "$PROJ/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac --release 8 \
  -g \
  -classpath "$JAR" \
  -d "$BUILD/classes" \
  -encoding UTF-8 \
  -nowarn \
  @"$BUILD/sources.txt" 2>&1 | grep -v "^warning:" || true
echo "class files: $(find "$BUILD/classes" -name '*.class' | wc -l)"

echo "== 4/6 d8 dex =="
mkdir -p "$BUILD/dex"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8" --release --lib "$JAR" --min-api 29 \
  --output "$BUILD/dex" \
  $(cat "$BUILD/classes.txt")
ls -la "$BUILD/dex"

echo "== 5/6 add classes.dex + zipalign =="
python3 -I - "$BUILD/base.apk" "$BUILD/dex/classes.dex" <<'PYEOF'
import sys, zipfile, shutil
apk, dex = sys.argv[1], sys.argv[2]
tmp = apk + '.tmp'
with zipfile.ZipFile(apk, 'r') as zin, zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        data = zin.read(item.filename)
        zout.writestr(item, data)
    zout.write(dex, 'classes.dex')
shutil.move(tmp, apk)
print('classes.dex added')
PYEOF
"$BT/zipalign" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

echo "== 6/6 sign =="
if [ ! -f "$PROJ/keystore.jks" ]; then
  keytool -genkeypair -v \
    -keystore "$PROJ/keystore.jks" -storepass weatherwall -keypass weatherwall \
    -alias weatherwall -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=WeatherWall, OU=Home, O=Personal, C=RU" >/dev/null 2>&1
  echo "keystore created"
fi
"$BT/apksigner" sign --ks "$PROJ/keystore.jks" --ks-pass pass:weatherwall \
  --key-pass pass:weatherwall --ks-key-alias weatherwall \
  --out "$OUT/WeatherWall.apk" "$BUILD/aligned.apk"

echo "== verify =="
"$BT/apksigner" verify --print-certs "$OUT/WeatherWall.apk"
ls -la "$OUT/WeatherWall.apk"
echo "BUILD OK"
