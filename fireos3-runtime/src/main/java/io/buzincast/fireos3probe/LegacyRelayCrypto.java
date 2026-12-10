package io.buzincast.fireos3probe;

/** Native cryptography for the shared BZCAST02 channel on API17. */
public final class LegacyRelayCrypto {
    static {System.loadLibrary("fireos3_probe");}
    private LegacyRelayCrypto() {}
    public static native byte[] deriveKey(byte[] code, byte[] salt, int iterations);
    public static native byte[] crypt(boolean encrypt,byte[] key,byte[] nonce,byte[] aad,byte[] data);
}
