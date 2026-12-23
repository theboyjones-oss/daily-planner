package org.dailyplanner.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Keeps the one Gmail account. The app password is encrypted with a key that never leaves the phone. */
final class Vault {
    private static final String KEY = "gmail";
    private final SharedPreferences prefs;

    Vault(Context c) { prefs = c.getSharedPreferences("mail", Context.MODE_PRIVATE); }

    private static SecretKey key() throws GeneralSecurityException, java.io.IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(KEY, null);
        if (k != null) return k;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }

    String user() { return prefs.getString("user", ""); }

    void set(String user, String pass) throws GeneralSecurityException, java.io.IOException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] d = c.doFinal(pass.getBytes(StandardCharsets.UTF_8));
        prefs.edit().putString("user", user).putString("iv", Base64.encodeToString(c.getIV(), Base64.NO_WRAP))
                .putString("pass", Base64.encodeToString(d, Base64.NO_WRAP)).apply();
    }

    String pass() throws GeneralSecurityException, java.io.IOException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(prefs.getString("pass", ""), Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    void clear() { prefs.edit().clear().apply(); }
}
