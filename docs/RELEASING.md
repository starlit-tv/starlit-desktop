# Releasing Starlit Desktop

The desktop client has an independent Semantic Versioning release line. The
authoritative version file is composeApp/Configuration/DesktopVersion.properties.
The tag must match VERSION_NAME and VERSION_CODE follows
MAJOR * 10000 + MINOR * 100 + PATCH (minor and patch are each 0–99).

## Prepare and publish

1. Merge reviewed feature and fix pull requests into Dev only after checks pass.
2. Update the version file and prepend exactly one release notes section in
   docs/RELEASE-NOTES.md, headed "## Starlit X.Y.Z".
3. Run the release policy, release notes, source security, localization, Windows
   installer and Linux packaging checks. Merge the release preparation PR only
   after all relevant CI checks pass.
4. Use the Start verified Starlit release workflow on Dev with the full merged
   commit SHA and annotated vX.Y.Z tag. The workflow verifies the commit and
   dispatches the established release publisher; do not create a competing release.
5. The publisher builds and smoke-tests the Windows installer, produces DEB,
   RPM, AppImage (and zsync) and Flatpak packages, verifies all SHA-256 checksums
   and attests the packages before publishing. Verify the release page and test
   an in-place upgrade. Never overwrite an already published version.

The first independent version is 2.0.0. Existing 1.x clients need a one-time
in-place update from the new desktop repository. Existing installation identities,
registry keys, storage paths and account-server configuration remain unchanged.

## Other platforms and prerequisites

Android and TV have independent release repositories. The Windows installer
can fetch the explicitly pinned, checksum-verified TV developer-preview package
from starlit-tv/starlit-tv. Its version is set independently in
composeApp/src/desktopMain/installer/windows/tv_installer_download.h; update
that pin only after verifying the target TV release. Desktop version bumps do
not change the TV package version. A missing preview must not damage an existing
installation.

macOS build support is retained, but the Windows/Linux publisher does not claim
a notarized macOS release. Use the existing build-macos-release-dmgs.sh script
and the signing/notarization process separately.

Configure the existing public tracking provider application IDs as Actions
variables and official account-server client settings as protected Actions
secrets. Do not commit secrets. Native Windows and macOS LFS objects are owned
by this repository and remain content-addressed. Preserve the pinned runtime
hash checks.
