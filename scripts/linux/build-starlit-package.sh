#!/usr/bin/env bash
# Build exactly one verified x86_64 Starlit Linux release package.
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "Usage: $0 <deb|rpm|appimage|flatpak> <version>" >&2
  exit 2
fi

format="$1"
version="$2"
if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Invalid release version: $version" >&2
  exit 2
fi

case "$format" in
  deb|rpm|appimage|flatpak) ;;
  *) echo "Unsupported Linux package format: $format" >&2; exit 2 ;;
esac

expected_version="$(sed -n 's/^VERSION_NAME=//p' composeApp/Configuration/DesktopVersion.properties | tr -d '\r')"
if [[ "$version" != "$expected_version" ]]; then
  echo "Version mismatch: $version is not $expected_version" >&2
  exit 1
fi

mkdir -p release
name="Starlit-Linux-x86_64-$version"
gradle_args=(
  '-Pcompose.desktop.packaging.checkJdkVendor=false'
  # Avoid two competing JVM heaps and a memory-starved Kotlin daemon.
  '-Dorg.gradle.jvmargs=-Xmx6144m -XX:MaxMetaspaceSize=1536m -Dfile.encoding=UTF-8'
  '-Pkotlin.compiler.execution.strategy=in-process'
  --max-workers=2 --no-configuration-cache --no-daemon --console=plain
)

copy_single_package() {
  local directory="$1" extension="$2" destination="$3"
  local candidates=()
  mapfile -t candidates < <(find "$directory" -maxdepth 1 -type f -name "*.$extension" | LC_ALL=C sort)
  if [[ ${#candidates[@]} -ne 1 ]]; then
    echo "Expected one $extension package in $directory; found ${#candidates[@]}." >&2
    exit 1
  fi
  cp -- "${candidates[0]}" "$destination"
  test -s "$destination"
}

case "$format" in
  deb)
    ./gradlew :composeApp:packageReleaseDeb "${gradle_args[@]}"
    package="release/$name.deb"
    copy_single_package composeApp/build/compose/binaries/main-release/deb deb "$package"
    bash scripts/linux/verify-linux-deb.sh "$package"
    [[ "$(dpkg-deb -f "$package" Package)" == "starlit" ]]
    verify_dir="$(mktemp -d "${RUNNER_TEMP:-/tmp}/starlit-deb-check.XXXXXX")"
    trap 'rm -rf -- "$verify_dir"' EXIT
    dpkg-deb -x "$package" "$verify_dir"
    python3 -B scripts/verify-installed-starlit-engine.py "$verify_dir" linux-x64
    ;;
  rpm)
    ./gradlew :composeApp:packageReleaseRpm "${gradle_args[@]}"
    package="release/$name.rpm"
    copy_single_package composeApp/build/compose/binaries/main-release/rpm rpm "$package"
    bash scripts/linux/verify-linux-rpm.sh "$package"
    [[ "$(rpm -qp --qf '%{NAME}' "$package")" == "starlit" ]]
    verify_dir="$(mktemp -d "${RUNNER_TEMP:-/tmp}/starlit-rpm-check.XXXXXX")"
    trap 'rm -rf -- "$verify_dir"' EXIT
    package_path="$PWD/$package"
    (cd "$verify_dir" && rpm2cpio "$package_path" | cpio -id --quiet)
    python3 -B scripts/verify-installed-starlit-engine.py "$verify_dir" linux-x64
    ;;
  appimage)
    tool="$RUNNER_TEMP/appimagetool-x86_64.AppImage"
    version_tool="1.9.1"
    expected_sha="ed4ce84f0d9caff66f50bcca6ff6f35aae54ce8135408b3fa33abfc3cb384eb0"
    curl --fail --silent --show-error --location \
      "https://github.com/AppImage/appimagetool/releases/download/$version_tool/appimagetool-x86_64.AppImage" \
      --output "$tool"
    echo "$expected_sha  $tool" | sha256sum --check --status
    chmod +x "$tool"
    export APPIMAGETOOL="$tool"
    export APPIMAGE_WEBSITE_URL="https://starlit.rrmtools.uk"
    owner="${GITHUB_REPOSITORY%%/*}"
    repository="${GITHUB_REPOSITORY#*/}"
    export APPIMAGE_UPDATE_INFORMATION="gh-releases-zsync|$owner|$repository|latest|Starlit-Linux-x86_64-*.AppImage.zsync"
    ./gradlew :composeApp:packageReleaseAppImage "${gradle_args[@]}"
    package="release/$name.AppImage"
    cp -- "composeApp/build/compose/release-appimages/$name.AppImage" "$package"
    test -s "$package"
    chmod +x "$package"
    verify_dir="$(mktemp -d "${RUNNER_TEMP:-/tmp}/starlit-appimage-check.XXXXXX")"
    trap 'rm -rf -- "$verify_dir"' EXIT
    package_path="$PWD/$package"
    (cd "$verify_dir" && "$package_path" --appimage-extract >/dev/null)
    python3 -B scripts/verify-installed-starlit-engine.py "$verify_dir/squashfs-root" linux-x64
    # Generate metadata at the release asset path with an explicit
    # same-directory URL. appimagetool may generate its own zsync metadata
    # in a tool-dependent location, so do not assume its output directory.
    zsyncmake -u "$name.AppImage" -o "$package.zsync" "$package"
    test -s "$package.zsync"
    grep -Fqx "URL: $name.AppImage" "$package.zsync"
    ;;
  flatpak)
    ./gradlew :composeApp:createReleaseDistributable "${gradle_args[@]}"
    app_root="$PWD/composeApp/build/compose/binaries/main-release/app/Starlit"
    if [[ -x "$app_root/Starlit/bin/Starlit" ]]; then
      app_root="$app_root/Starlit"
    fi
    if [[ ! -x "$app_root/bin/Starlit" ]]; then
      echo "Cannot find the Starlit Linux launcher in $app_root" >&2
      exit 1
    fi
    python3 -B scripts/verify-installed-starlit-engine.py "$app_root" linux-x64
    sudo flatpak remote-add --if-not-exists flathub https://dl.flathub.org/repo/flathub.flatpakrepo
    sudo flatpak install --system --noninteractive --assumeyes flathub org.gnome.Platform//50 org.gnome.Sdk//50
    work="$RUNNER_TEMP/starlit-flatpak-source"
    mkdir -p "$work"
    cp scripts/linux/nuvio-launcher.sh scripts/linux/linux-shortcut-definition.sh \
       scripts/linux/uk.rrmtools.Starlit.metainfo.xml scripts/linux/nuvio-flatpak.yml "$work/"
    sed -i "s|version=\"0.0.0\"|version=\"$version\"|" "$work/uk.rrmtools.Starlit.metainfo.xml"
    sed -i "s|date=\"1970-01-01\"|date=\"$(date -u +%F)\"|" "$work/uk.rrmtools.Starlit.metainfo.xml"
    sed -i "s|\${app_root}|$app_root|g" "$work/nuvio-flatpak.yml"
    flatpak-builder --repo="$RUNNER_TEMP/starlit-flatpak-repo" --force-clean \
      "$RUNNER_TEMP/starlit-flatpak-build" "$work/nuvio-flatpak.yml"
    package="release/$name.flatpak"
    flatpak build-bundle "$RUNNER_TEMP/starlit-flatpak-repo" "$package" uk.rrmtools.Starlit
    test -s "$package"
    ;;
esac

(
  cd release
  case "$format" in
    appimage) sha256sum "$name.AppImage" "$name.AppImage.zsync" > SHA256SUMS-linux-appimage.txt ;;
    *) sha256sum "$name.$format" > "SHA256SUMS-linux-$format.txt" ;;
  esac
  sha256sum --check "SHA256SUMS-linux-$format.txt"
)
echo "Linux $format package and checksums are ready."
