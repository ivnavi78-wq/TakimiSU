#!/usr/bin/env bash
# Generate disposable local extension packages; no app release keys or network access.
set -euo pipefail
out=$(realpath -m "$1")
sdk_tools=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -1 | xargs dirname)
platform="$ANDROID_HOME/platforms/android-37.0/android.jar"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$out" "$tmp/classes" "$tmp/dex"
cd "$tmp"
# Compile against the common four-property HttpSource ABI. Only the concrete class is packaged.
cat > HttpSource.java <<'JAVA'
package eu.kanade.tachiyomi.source.online;
public abstract class HttpSource {
    public abstract String getName();
    public abstract String getLang();
    public abstract String getBaseUrl();
    public abstract boolean getSupportsLatest();
}
JAVA
# Compile against the Android ConfigurableSource ABI without packaging any host classes.
cat > PreferenceScreen.java <<'JAVA'
package androidx.preference;
public class PreferenceScreen {}
JAVA
cat > ConfigurableSource.java <<'JAVA'
package eu.kanade.tachiyomi.source;
public interface ConfigurableSource {
    void setupPreferenceScreen(androidx.preference.PreferenceScreen screen);
}
JAVA
cat > Fixture.java <<'JAVA'
package dev.takimisu.fixture;
public final class Fixture extends eu.kanade.tachiyomi.source.online.HttpSource
        implements eu.kanade.tachiyomi.source.ConfigurableSource {
    public void setupPreferenceScreen(androidx.preference.PreferenceScreen screen) {}

    // Synthetic values only. Exercise opaque extensions which do not use the host's private prefix.
    public void populateFixture(android.content.SharedPreferences prefs) {
        if (!prefs.edit()
                .putString("language", "ru")
                .putString("layout", "{\"sort\":\"date\",\"show_username\":true}")
                .putString("server.hostname", "fixture.invalid")
                .putString("TokenStore", "fixture-private")
                .putString("bundle", "{\"accounts\":[{\"access_token\":\"fixture-private\"}]}")
                .putString("profile", "https://fixture.invalid/?api_key=fixture-private")
                .putStringSet("headers", new java.util.HashSet<String>(
                        java.util.Arrays.asList("Accept: */*", "Authorization: Bearer fixture-private")))
                .putBoolean("auto_upload_logs", true)
                .putBoolean("sync_privateSettings", true)
                .commit()) throw new IllegalStateException();
    }
    public String getName() { return "R7A fixture"; }
    public String getLang() { return "en"; }
    public String getBaseUrl() { return "https://localhost"; }
    public boolean getSupportsLatest() { return false; }
}
JAVA
javac --release 8 -cp "$platform" -d classes HttpSource.java PreferenceScreen.java ConfigurableSource.java Fixture.java
jar cf stub.jar -C classes eu -C classes androidx
"$sdk_tools/d8" --min-api 36 --lib "$platform" --classpath stub.jar --output dex classes/dev/takimisu/fixture/Fixture.class
for key in old new; do
  keytool -genkeypair -alias fixture -keystore "$key.p12" -storetype PKCS12 -storepass android -keypass android \
    -keyalg RSA -keysize 2048 -validity 10 -dname "CN=localhost" -ext SAN=dns:localhost,ip:127.0.0.1
done
cp old.p12 "$out/loopback.p12"
"$sdk_tools/apksigner" rotate --out lineage --old-signer --ks old.p12 --ks-pass pass:android --new-signer --ks new.p12 --ks-pass pass:android
for generation in 1.4 1.6; do
  code=${generation/./}
  cat > AndroidManifest.xml <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.takimisu.fixture.r7a"
 android:versionCode="$code" android:versionName="$generation.1">
 <uses-sdk android:minSdkVersion="36" android:targetSdkVersion="36"/>
 <uses-feature android:name="tachiyomi.extension" android:required="false"/>
 <application android:label="Tachiyomi: R7A fixture"><meta-data android:name="tachiyomi.extension.class"
 android:value="dev.takimisu.fixture.Fixture"/></application></manifest>
XML
  "$sdk_tools/aapt2" link --manifest AndroidManifest.xml -I "$platform" -o unsigned.apk
  zip -q -j unsigned.apk dex/classes.dex
  "$sdk_tools/zipalign" -f 4 unsigned.apk aligned.apk
  args=(--ks old.p12 --ks-pass pass:android)
  if [[ "$generation" == 1.6 ]]; then
    args+=(--next-signer --ks new.p12 --ks-pass pass:android --lineage lineage --rotation-min-sdk-version 33)
  fi
  "$sdk_tools/apksigner" sign "${args[@]}" --out "$out/ext-$generation.apk" aligned.apk
  "$sdk_tools/apksigner" verify "$out/ext-$generation.apk"
done
