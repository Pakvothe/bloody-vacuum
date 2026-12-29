package ar.fran.bloody.vacuum;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The pairing (server, certificate pin and this phone's secret), encrypted with a key that cannot leave this phone,
 * in the folder that is never backed up. Nothing here logs, and no exception carries the secret.
 */
final class Vault {
    private static final String STORE = "AndroidKeyStore", ALIAS = "pairing", MODE = "AES/GCM/NoPadding";

    private Vault() {}

    static final class Pairing {
        String host, pin, secret;
        int port;
    }

    private static synchronized SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(ALIAS, null);
        if (key != null) return key;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    private static File file(Context c) {
        return new File(c.getNoBackupFilesDir(), "pairing");
    }

    static void put(Context c, Pairing p) throws IOException {
        try {
            seal(c, p);
        } catch (IOException e) {
            // A key that got damaged would fail for ever: once more with a new one.
            try {
                KeyStore store = KeyStore.getInstance(STORE);
                store.load(null);
                store.deleteEntry(ALIAS);
            } catch (GeneralSecurityException ignored) {
                throw e;
            }
            seal(c, p);
        }
    }

    private static void seal(Context c, Pairing p) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance(MODE);
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV(), sealed = cipher.doFinal(
                    (p.host + "\n" + p.port + "\n" + p.pin + "\n" + p.secret).getBytes(StandardCharsets.UTF_8));
            File f = file(c), tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(iv.length);
                out.write(iv);
                out.write(sealed);
                out.getFD().sync();
            }
            if (!tmp.renameTo(f)) throw new IOException("Cannot save");
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IOException("Keystore", e);
        }
    }

    /** Null when there is none or it cannot be read any more; the person then pairs again. */
    static Pairing get(Context c) {
        File f = file(c);
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] all = new byte[(int) f.length()];
            new java.io.DataInputStream(in).readFully(all);
            int n = all[0];
            Cipher cipher = Cipher.getInstance(MODE);
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 1, n));
            String[] s = new String(cipher.doFinal(all, 1 + n, all.length - 1 - n), StandardCharsets.UTF_8).split("\n");
            Pairing p = new Pairing();
            p.host = s[0];
            p.port = Integer.parseInt(s[1]);
            p.pin = s[2];
            p.secret = s[3];
            return p;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            return null;
        }
    }

    static void forget(Context c) {
        file(c).delete();
    }
}
