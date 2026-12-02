# Sourced by the build and test scripts: finds the JDK and the Android SDK.
TOOLS="${CAR_TOOLS:-$ROOT/../.tools}"
export JAVA_HOME="${JAVA_HOME:-$TOOLS/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-$TOOLS/sdk}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
for need in "$JAVA_HOME/bin/javac" "$BT/aapt2" "$JAR"; do
  [ -e "$need" ] || { echo "Missing $need. Set CAR_TOOLS, or JAVA_HOME and ANDROID_HOME." >&2; exit 1; }
done

# SHA-256 of the certificate that signed every Car Probe on the unit. Android installs an update only if it is signed
# with the same certificate, so nothing signed with another key may be built or released.
PROBE_CERT=7fbcacec103e84ed495a321ae4b6d3e8d1547c6ef4455894bb1b5a406d650481
