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
