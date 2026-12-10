package io.buzincast.legacy;

import io.buzincast.media.MirrorCipher;
import io.buzincast.media.SecureMirrorChannel;
import io.buzincast.fireos3probe.LegacyRelayCrypto;
import java.nio.charset.Charset;
import java.util.Arrays;
import javax.crypto.spec.SecretKeySpec;

/** Uses the shared channel with API17's explicitly selected crypto binding. */
public final class LegacyMirrorCipher implements MirrorCipher {
    public static final LegacyMirrorCipher INSTANCE=new LegacyMirrorCipher();
    private LegacyMirrorCipher() {}
    public static SecretKeySpec deriveKey(String code, byte[] salt) {
        String normalized=SecureMirrorChannel.Companion.normalizeCode(code);
        if (!normalized.matches("[A-Z0-9]{12}")) {
            return SecureMirrorChannel.Companion.deriveKey(code,salt);
        }
        byte[] password=normalized.getBytes(Charset.forName("US-ASCII"));
        byte[] key=null;
        try {
            key=LegacyRelayCrypto.deriveKey(password,salt,SecureMirrorChannel.KEY_DERIVATION_ITERATIONS);
            return new SecretKeySpec(key,"AES");
        } finally {
            Arrays.fill(password,(byte)0);
            if(key!=null)Arrays.fill(key,(byte)0);
        }
    }
    @Override public byte[] crypt(boolean encrypt,SecretKeySpec key,byte[] nonce,byte[] aad,byte[] data) {
        byte[] owned=key.getEncoded();
        try {return LegacyRelayCrypto.crypt(encrypt,owned,nonce,aad,data);}
        finally {Arrays.fill(owned,(byte)0);}
    }
}
