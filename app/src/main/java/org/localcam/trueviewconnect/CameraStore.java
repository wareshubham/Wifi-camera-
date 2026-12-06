package org.localcam.trueviewconnect;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;

final class CameraStore {
    private static final String ALIAS = "localcam.camera.v1";
    private final SharedPreferences prefs;
    CameraStore(Context c) { prefs = c.getSharedPreferences("cameras_encrypted", Context.MODE_PRIVATE); }
    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()); gen.generateKey();
        }
        return (SecretKey) ks.getKey(ALIAS, null);
    }
    List<CameraRecord> load() throws Exception {
        List<CameraRecord> out = new ArrayList<>();
        String saved = prefs.getString("data", null); if (saved == null) return out;
        String[] parts = saved.split(":", 2);
        if (parts.length != 2) throw new IllegalStateException("Invalid camera storage");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        JSONArray array = new JSONArray(new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8));
        for (int i = 0; i < array.length(); i++) out.add(new CameraRecord(array.getJSONObject(i)));
        return out;
    }
    void save(List<CameraRecord> records) throws Exception {
        JSONArray array = new JSONArray(); for (CameraRecord r : records) array.put(r.json());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key());
        String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
        String data = Base64.encodeToString(cipher.doFinal(array.toString().getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        if (!prefs.edit().putString("data", iv + ":" + data).commit()) throw new IllegalStateException("Camera storage write failed");
    }
    void clear() throws Exception {
        if (!prefs.edit().clear().commit()) throw new IllegalStateException("Camera storage reset failed");
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null); ks.deleteEntry(ALIAS);
    }
}
