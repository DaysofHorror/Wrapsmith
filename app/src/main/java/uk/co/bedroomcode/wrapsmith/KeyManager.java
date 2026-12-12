package uk.co.bedroomcode.wrapsmith;

import android.content.Context;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.Enumeration;

/**
 * The one signing key every generated app is signed with. It's created on first use and
 * kept in Wrapsmith's private storage. Keep a backup: if it's lost, apps already
 * installed can't be updated (only uninstalled and reinstalled).
 */
public final class KeyManager {

    public static final class Keys {
        public final PrivateKey key;
        public final X509Certificate cert;

        Keys(PrivateKey key, X509Certificate cert) {
            this.key = key;
            this.cert = cert;
        }

        /** Short SHA-256 fingerprint of the certificate, for display. */
        public String fingerprint() {
            try {
                byte[] d = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < 6; i++) b.append(String.format("%02X", d[i])).append(i < 5 ? ":" : "");
                return b.toString();
            } catch (Exception e) {
                return "?";
            }
        }
    }

    private static final String FILE = "signing-key.p12";
    private static final char[] PASSWORD = "wrapsmith".toCharArray();
    private static final String ALIAS = "wrapsmith";

    private KeyManager() {}

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    public static boolean exists(Context c) {
        return file(c).exists();
    }

    public static synchronized Keys loadOrCreate(Context c) throws Exception {
        File f = file(c);
        if (f.exists()) return parse(Files.readAllBytes(f.toPath()));
        byte[] p12 = generate();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(p12);
        }
        return parse(p12);
    }

    public static byte[] export(Context c) throws Exception {
        loadOrCreate(c);
        return Files.readAllBytes(file(c).toPath());
    }

    /** Replaces the key with a backup. Throws if the file isn't a Wrapsmith key. */
    public static synchronized Keys importKey(Context c, byte[] p12) throws Exception {
        Keys k = parse(p12);
        try (FileOutputStream out = new FileOutputStream(file(c))) {
            out.write(p12);
        }
        return k;
    }

    private static Keys parse(byte[] p12) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(new ByteArrayInputStream(p12), PASSWORD);
        String alias = ALIAS;
        if (!ks.isKeyEntry(alias)) {
            alias = null;
            for (Enumeration<String> e = ks.aliases(); e.hasMoreElements(); ) {
                String a = e.nextElement();
                if (ks.isKeyEntry(a)) {
                    alias = a;
                    break;
                }
            }
            if (alias == null) throw new IOException("No signing key in that file");
        }
        PrivateKey key = (PrivateKey) ks.getKey(alias, PASSWORD);
        Certificate cert = ks.getCertificate(alias);
        if (key == null || !(cert instanceof X509Certificate)) throw new IOException("Not a usable signing key");
        return new Keys(key, (X509Certificate) cert);
    }

    private static byte[] generate() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(3072, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();

        X500Name dn = new X500Name("CN=Bedroom Code Studios, O=Wrapsmith, C=GB");
        long now = System.currentTimeMillis();
        Date from = new Date(now - 24L * 3600 * 1000);
        Date to = new Date(now + 50L * 365 * 24 * 3600 * 1000);
        BigInteger serial = new BigInteger(64, new SecureRandom()).abs().add(BigInteger.ONE);
        X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(dn, serial, from, to, dn, kp.getPublic());
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate());
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(builder.build(signer));

        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(ALIAS, kp.getPrivate(), PASSWORD, new Certificate[]{cert});
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ks.store(bo, PASSWORD);
        return bo.toByteArray();
    }
}
