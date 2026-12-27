#!/bin/sh
# Compilare VLC Android pentru un singur ABI, ales explicit la apel:
#   sh wsl_compile.sh arm     -> armeabi-v7a (ARM32)
#   sh wsl_compile.sh arm64   -> arm64-v8a   (ARM64)
# Fara argument valid scriptul se opreste (nu mai exista default silentios pe arm64).
TARGET_ABI="$1"
case "$TARGET_ABI" in
    arm|armeabi-v7a)
        TARGET_ABI="arm"
        ;;
    arm64|arm64-v8a)
        TARGET_ABI="arm64"
        ;;
    *)
        echo "Utilizare: sh wsl_compile.sh <arm|arm64>" 1>&2
        echo "  arm    -> compileaza armeabi-v7a (ARM32)" 1>&2
        echo "  arm64  -> compileaza arm64-v8a (ARM64)" 1>&2
        exit 1
        ;;
esac

# Configurare căi SDK/NDK Linux (specifice mediului WSL)
export ANDROID_SDK=$HOME/android-sdk
export ANDROID_HOME=$HOME/android-sdk
export ANDROID_SDK_ROOT=$HOME/android-sdk
export ANDROID_NDK=$HOME/android-ndk-r21e

# Daca exista deja local.properties.bak, o rulare anterioara nu s-a restaurat
# corect (scriptul a fost intrerupt inainte de finalul ei). Nu continuam orb -
# am salva fisierul deja stricat drept "backup" bun si am pierde definitiv
# valorile originale de Windows.
if [ -f local.properties.bak ]; then
    echo "EROARE: local.properties.bak exista deja dintr-o rulare anterioara nefinalizata." 1>&2
    echo "Verifica manual local.properties / local.properties.bak inainte de a rula din nou." 1>&2
    exit 1
fi

# Backup local.properties (Windows) pentru a nu strica mediul Android Studio
if [ -f local.properties ]; then
    cp local.properties local.properties.bak
fi

# Restaureaza local.properties indiferent cum se termina scriptul: iesire
# normala, eroare in compile.sh, Ctrl-C, sau terminalul WSL inchis brusc.
restore_local_properties() {
    if [ -f local.properties.bak ]; then
        mv local.properties.bak local.properties
        echo "Restaurat local.properties pentru Windows."
    fi
}
trap restore_local_properties EXIT INT TERM HUP

# Limitează paralelismul la 8 thread-uri pentru stabilitatea sistemului de fișiere
export MAKEFLAGS="-j8"

# PATH standard pentru Linux
export PATH=$ANDROID_SDK/cmdline-tools/latest/bin:$ANDROID_SDK/platform-tools:$ANDROID_SDK/build-tools/34.0.0:$HOME/android-ndk-r21e/toolchains/llvm/prebuilt/linux-x86_64/bin:$(pwd)/libvlcjni/vlc/extras/tools/build/bin:$PATH

cd "$(dirname "$0")"

# Rulăm compilarea oficială VideoLAN pentru ABI-ul ales
# Notă: compile.sh va modifica local.properties cu căile de Linux de mai sus
sh buildsystem/compile.sh -a "$TARGET_ABI" -b
BUILD_EXIT_CODE=$?

# Propagăm eșecul real al compilării (fără asta, un compile.sh oprit de "set -e"
# la jumătate ar fi raportat drept succes de scriptul acesta).
if [ "$BUILD_EXIT_CODE" -ne 0 ]; then
    echo "EROARE: buildsystem/compile.sh a esuat (cod $BUILD_EXIT_CODE) pentru ABI $TARGET_ABI." 1>&2
    exit "$BUILD_EXIT_CODE"
fi
