import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { versionCode, versionParts, nextVersion, compareVersions, validateRelease } from './release-policy.mjs';

const notes = '## Starlit 1.1.0\n\n### Improvements\n\n- More reliable account synchronization.\n\n## Starlit 1.0.48\n\n- Previous release.\n';
const properties = 'VERSION_NAME=1.1.0\nVERSION_CODE=10100\n';

test('stable semver and monotonic Android build code', () => {
  assert.deepEqual(versionParts('v1.1.0'), [1, 1, 0]);
  assert.equal(versionCode('1.0.48'), 10048);
  assert.equal(versionCode('1.1.0'), 10100);
  assert.equal(versionCode('2.0.0'), 20000);
  assert.throws(() => versionCode('1.100.0'), /at most 99/);
  assert.throws(() => versionParts('v1.01.0'), /stable/);
  assert.throws(() => versionParts('1.1.0-rc.1'), /stable/);
});

test('major, minor and patch bumps keep semantic meaning', () => {
  assert.equal(nextVersion('1.0.48', 'major'), '2.0.0');
  assert.equal(nextVersion('1.0.48', 'minor'), '1.1.0');
  assert.equal(nextVersion('1.0.48', 'patch'), '1.0.49');
  assert.equal(compareVersions('1.1.0', '1.0.48'), 1);
  assert.equal(compareVersions('v1.0.9', 'v1.0.48'), -1);
  assert.throws(() => nextVersion('1.0.48', 'breaking'), /must be/);
});

test('release checks enforce tag, version code, notes and increasing version', () => {
  assert.deepEqual(validateRelease({ properties, notes, tag: 'v1.1.0', existingTags: ['v1.0.48'] }),
    { version: '1.1.0', code: 10100 });
  assert.throws(() => validateRelease({ properties, notes, tag: 'v1.0.49' }), /does not match/);
  assert.throws(() => validateRelease({ properties: properties.replace('10100', '10049'), notes, tag: 'v1.1.0' }), /VERSION_CODE/);
  assert.throws(() => validateRelease({ properties, notes, tag: 'v1.1.0', existingTags: ['v1.1.1'] }), /higher than/);
  assert.throws(() => validateRelease({ properties, notes: notes.replace('More reliable account synchronization.', 'TODO'), tag: 'v1.1.0' }), /placeholders/);
  assert.throws(() => validateRelease({ properties, notes: '## Starlit 1.0.48\n- Old.\n', tag: 'v1.1.0' }), /found 0/);
});

test('Windows release uses pinned same-repository LFS runtimes and verifies both binaries', () => {
  const workflow = readFileSync(new URL('./workflows/windows-release.yml', import.meta.url), 'utf8');
  assert.match(workflow, /git lfs fetch origin "refs\/tags\/\$env:RELEASE_TAG"/,
    'release Windows job must retrieve exact tagged LFS objects from its own repository');
  assert.match(workflow, /59d68b9670699b30d2c3d47bd29b1856dbde92ade136fa57711413a5c3e07b10/,
    'libmpv pinned SHA-256 must be checked');
  assert.match(workflow, /13031185a54abe0f729f9f3bdb7271a349a89ac8c559327d773c66007ed604f4/,
    'TorrServer pinned SHA-256 must be checked');
  assert.doesNotMatch(workflow, /git lfs fetch https?:\/\//,
    'release jobs must not depend on third-party Git LFS quotas');
});


test('desktop publication is independent of phone and TV builds', () => {
  const workflow = readFileSync(new URL('./workflows/windows-release.yml', import.meta.url), 'utf8');
  assert.match(workflow, /needs: \[windows, linux\]/);
  assert.doesNotMatch(workflow, /:androidApp:|:tvApp:|android-sign|tizen-preview|webos-preview/);
  for (const extension of ['.exe', '.deb', '.rpm', '.AppImage', '.AppImage.zsync', '.flatpak']) {
    assert.ok(workflow.includes(extension));
  }
  assert.match(workflow, /sha256sum --check SHA256SUMS.txt/);
  assert.match(workflow, /actions\/attest-build-provenance/);
});
test('the reusable Linux release cannot cancel the direct PR packaging workflow', () => {
  const linux = readFileSync(new URL('./workflows/linux-packages.yml', import.meta.url), 'utf8');
  assert.ok(linux.includes('group: starlit-linux-packages-${{ inputs.release_tag || github.event.pull_request.number || github.ref }}'));
});
