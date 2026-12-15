#!/bin/bash
# Build GhostMesh.apk without Gradle: aapt2 + Kotlin compiler (embeddable) + d8.
# Nearby Connections AARs are downloaded once into build/deps and merged manually
# (resources compiled, manifest entries merged, classes dexed).
set -e
cd "$(dirname "$0")"
SDK="${ANDROID_SDK:-$HOME/workspace/tools/android-build/sdk}"
JDK="${JAVA_HOME:-$HOME/workspace/tools/android-build/jdk}"
GRADLE_LIB="$HOME/workspace/tools/android-build/gradle-8.11.1/lib"
export PATH="$JDK/bin:$PATH"
BT="$SDK/build-tools/34.0.0"; JAR="$SDK/platforms/android-34/android.jar"
DEPS=build/deps
mkdir -p "$DEPS" build/classes build/gen build/dex dist

fetch() { # group-path artifact version ext
  local file="$DEPS/$2-$3.$4"
  if [ ! -f "$file" ]; then
    echo "Downloading $2-$3.$4"
    curl -sfL "https://dl.google.com/dl/android/maven2/$1/$2/$3/$2-$3.$4" -o "$file"
  fi
}
fetch com/google/android/gms play-services-nearby 18.7.0 aar
fetch com/google/android/gms play-services-base 18.0.1 aar
fetch com/google/android/gms play-services-basement 18.0.0 aar
fetch com/google/android/gms play-services-tasks 18.0.1 aar
fetch androidx/core core 1.0.0 aar
fetch androidx/collection collection 1.0.0 jar
fetch androidx/annotation annotation 1.0.0 jar

# Extract AARs
rm -rf build/aar && mkdir -p build/aar
for aar in "$DEPS"/*.aar; do
  name=$(basename "$aar" .aar)
  mkdir -p "build/aar/$name"
  (cd "build/aar/$name" && unzip -oq "../../deps/$name.aar")
done

# Merge library manifest entries into our manifest
python3 tools/merge_manifest.py app/src/main/AndroidManifest.xml build/aar build/AndroidManifest.xml

# Compile resources: ours + each library res dir
rm -rf build/res-zips && mkdir -p build/res-zips
"$BT/aapt2" compile --dir app/src/main/res -o build/res-zips/app.zip
i=0
for d in build/aar/*/res; do
  if [ -d "$d" ] && [ -n "$(ls -A "$d")" ]; then
    i=$((i+1))
    "$BT/aapt2" compile --dir "$d" -o "build/res-zips/lib$i.zip"
  fi
done
EXTRA_PACKAGES=$(python3 tools/list_packages.py build/aar)
echo "Extra R packages: $EXTRA_PACKAGES"
"$BT/aapt2" link -o build/app-unsigned.apk -I "$JAR" --manifest build/AndroidManifest.xml \
  --java build/gen --min-sdk-version 26 --target-sdk-version 34 \
  --extra-packages "$EXTRA_PACKAGES" --auto-add-overlay \
  build/res-zips/*.zip

# Compile Kotlin sources
DEP_JARS=$(ls build/aar/*/classes.jar "$DEPS"/collection-1.0.0.jar "$DEPS"/annotation-1.0.0.jar | tr '\n' ':')
rm -rf build/classes && mkdir -p build/classes
java -cp "$GRADLE_LIB/kotlin-compiler-embeddable-2.0.20.jar:$GRADLE_LIB/kotlin-stdlib-2.0.20.jar:$GRADLE_LIB/annotations-24.0.1.jar:$GRADLE_LIB/kotlinx-coroutines-core-jvm-1.6.4.jar:$GRADLE_LIB/trove4j-1.0.20200330.jar" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -classpath "$JAR:$GRADLE_LIB/kotlin-stdlib-2.0.20.jar:$DEP_JARS" -jvm-target 1.8 -no-stdlib -no-reflect \
  -d build/classes $(find app/src/main/java -name '*.kt') $(find build/gen -name '*.java') 2>&1 | grep -v '^warning:' || true
test -f build/classes/com/ghostmesh/app/MainActivity.class

# Dex everything
rm -rf build/dex && mkdir -p build/dex
"$BT/d8" --lib "$JAR" --min-api 26 --output build/dex \
  $(find build/classes -name '*.class') \
  build/aar/*/classes.jar "$DEPS"/collection-1.0.0.jar \
  "$GRADLE_LIB/kotlin-stdlib-2.0.20.jar"
cd build
for d in dex/classes*.dex; do
  n=$(basename "$d")
  cp "$d" "$n" && zip -q app-unsigned.apk "$n" && rm "$n"
done
cd ..
"$BT/zipalign" -f 4 build/app-unsigned.apk build/app-aligned.apk
if [ ! -f build/ghostmesh.keystore ]; then
  keytool -genkeypair -keystore build/ghostmesh.keystore -storepass ghostmesh -keypass ghostmesh \
    -alias ghostmesh -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=GhostMesh,O=Alieno,C=IN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --min-sdk-version 26 --v1-signing-enabled true --v2-signing-enabled true \
  --v3-signing-enabled true --ks build/ghostmesh.keystore --ks-pass pass:ghostmesh \
  --key-pass pass:ghostmesh --out dist/GhostMesh-v1.6.apk build/app-aligned.apk
"$BT/apksigner" verify dist/GhostMesh-v1.6.apk && ls -lh dist/GhostMesh-v1.6.apk
sha256sum dist/GhostMesh-v1.6.apk
