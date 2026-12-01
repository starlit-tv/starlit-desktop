package com.nuvio.app.features.player.skip

/** Unverified and anonymous profiles can learn locally but can never enter a portable scope. */
internal fun fingerprintProfileIdentity(
    server: String,
    account: String,
    anonymous: Boolean,
    profileIndex: Int,
    profileOwner: String,
    profileId: String,
    createdAt: String,
    portableOnly: Boolean,
): String? {
    val serverIdentity = server.trim().trimEnd('/')
    if (serverIdentity.isBlank() || account.isBlank()) return null
    val verified = !anonymous && profileOwner == account && profileId.isNotBlank() && createdAt.isNotBlank()
    if (portableOnly && !verified) return null
    val namespace = when {
        anonymous -> "fingerprint-anonymous-profile-v2"
        verified -> "fingerprint-profile-v2"
        else -> "fingerprint-unverified-profile-v2"
    }
    return fingerprintDigest(namespace, serverIdentity, account, profileIndex.toString(), profileId, createdAt)
}
