package io.github.dl4p1n.waypoint.core.crypto

/** [size] bytes from the platform's secure random source: SecureRandom on Android, SecRandomCopyBytes on iPhone. */
expect fun secureRandomBytes(size: Int): ByteArray
