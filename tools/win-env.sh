#!/usr/bin/env bash
# Windows (Git Bash) build environment. Source it, then use build.sh / test.sh as usual:
#   source tools/win-env.sh && bash test.sh && bash build.sh
# First run downloads the Kotlin compiler (the version CI uses) to ~/.ruta-toolchain, outside the
# project. Needs a JDK 17+, Python 3 and an Android SDK with build-tools 36.0.0 + platform android-36.
RUTA_TOOLCHAIN="${RUTA_TOOLCHAIN:-$HOME/.ruta-toolchain}"
RUTA_KOTLIN_VERSION="${RUTA_KOTLIN_VERSION:-2.4.21}"
if [[ ! -e "$RUTA_TOOLCHAIN/kotlinc/lib/kotlin-stdlib.jar" ]]; then
    echo "win-env: downloading Kotlin $RUTA_KOTLIN_VERSION to $RUTA_TOOLCHAIN" >&2
    mkdir -p "$RUTA_TOOLCHAIN"
    curl -fsSL -o "$RUTA_TOOLCHAIN/kotlinc.zip" \
        "https://github.com/JetBrains/kotlin/releases/download/v$RUTA_KOTLIN_VERSION/kotlin-compiler-$RUTA_KOTLIN_VERSION.zip" \
        && unzip -q "$RUTA_TOOLCHAIN/kotlinc.zip" -d "$RUTA_TOOLCHAIN" && rm -f "$RUTA_TOOLCHAIN/kotlinc.zip"
fi
export PATH="$RUTA_TOOLCHAIN/kotlinc/bin:$PATH"
export KOTLIN_LIB="$RUTA_TOOLCHAIN/kotlinc/lib"
# The SDK that has build-tools 36.0.0; POSIX form so classpaths join with ':' and convert cleanly.
if [[ -z "${RUTA_ANDROID_SDK:-}" ]]; then
    for _sdk in "${LOCALAPPDATA:-}/Android/Sdk" "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
        [[ -n "$_sdk" && -d "$_sdk/build-tools/${ANDROID_BUILD_TOOLS:-36.0.0}" ]] && { RUTA_ANDROID_SDK="$_sdk"; break; }
    done
    unset _sdk
fi
[[ -n "${RUTA_ANDROID_SDK:-}" ]] && export ANDROID_HOME="$(cygpath -u "$RUTA_ANDROID_SDK")"
