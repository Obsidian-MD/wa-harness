package com.wa.harness.clone;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import com.android.apksig.ApkSigner;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigInteger;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Calendar;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import javax.security.auth.x500.X500Principal;

/**
 * Builds a copy of the running harness APK under another package name, so it installs side by side with its
 * own data and sandbox. Only the manifest's package and label change; the code keeps its com.wa.harness classes.
 */
public final class WaApkCloner {
    public static final String BASE_PACKAGE = "com.wa.harness";
    private static final String BASE_LABEL = "WA Harness";
    private static final String MANIFEST = "AndroidManifest.xml";
    private static final String KEY_ALIAS = "wa_harness_clone_signer";
    private static final int PAGE_ALIGNMENT = 16384;

    private WaApkCloner() {}

    /** First com.wa.harness.cN, N >= 2, that is not installed for this user. */
    public static int nextCloneNumber(Context context) {
        PackageManager pm = context.getPackageManager();
        for (int n = 2; ; n++) {
            try {
                pm.getPackageInfo(packageFor(n), 0);
            } catch (PackageManager.NameNotFoundException e) {
                return n;
            }
        }
    }

    public static String packageFor(int n) {
        return BASE_PACKAGE + ".c" + n;
    }

    public static String labelFor(int n) {
        return BASE_LABEL + " " + n;
    }

    /**
     * Writes the signed clone APK to {@code out} and checks that Android reads it as the new package.
     * The copy carries assets/clone.json with its name and icon. The chosen picture replaces the bytes of the
     * Icon01 foreground, the alias enabled by default, so the installer and launcher show it from the start.
     */
    public static void build(Context context, WaCloneInfo info, byte[] customIcon, File out) throws Exception {
        int n = info.number;
        // The harness context reports WhatsApp's package and APKs; getOpPackageName() stays the real one.
        String selfPackage = context.getOpPackageName();
        ApplicationInfo self = context.getPackageManager().getApplicationInfo(selfPackage, 0);
        if (self.splitSourceDirs != null && self.splitSourceDirs.length > 0) {
            throw new IOException("harness instalado em splits; instale como APK único para clonar");
        }
        String newPackage = packageFor(n);
        String newLabel = info.name;
        CharSequence label = self.nonLocalizedLabel != null ? self.nonLocalizedLabel : BASE_LABEL;

        android.content.res.Resources res = com.wa.harness.settings.WaSettingsUi.ownResources(context);
        String iconPath = resourcePath(res, WaIcons.DEFAULT);
        if (info.icon == WaIcons.CUSTOM && customIcon == null) throw new IOException("imagem do ícone ausente");

        File unsigned = new File(out.getParentFile(), out.getName() + ".unsigned");
        try (ZipFile src = new ZipFile(self.sourceDir);
             ZipOutputStream dst = new ZipOutputStream(new FileOutputStream(unsigned))) {
            byte[] icon = customIcon;
            if (info.icon != WaIcons.CUSTOM) {
                ZipEntry preset = src.getEntry(resourcePath(res, info.icon));
                if (preset == null) throw new IOException("ícone " + info.icon + " não encontrado no APK");
                icon = read(src.getInputStream(preset));
            }
            Enumeration<? extends ZipEntry> entries = src.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith("META-INF/") || name.equals(WaCloneInfo.ASSET) || name.equals(WaCloneInfo.ICON_ASSET)) continue;
                byte[] data = name.equals(iconPath) ? icon : read(src.getInputStream(entry));
                if (name.equals(MANIFEST)) {
                    data = WaAxmlStrings.replace(data, Map.of(
                            selfPackage, newPackage,
                            selfPackage + ".status", newPackage + ".status",
                            label.toString(), newLabel));
                }
                ZipEntry copy = new ZipEntry(name);
                if (entry.getMethod() == ZipEntry.STORED) {
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    copy.setMethod(ZipEntry.STORED);
                    copy.setSize(data.length);
                    copy.setCompressedSize(data.length);
                    copy.setCrc(crc.getValue());
                }
                dst.putNextEntry(copy);
                dst.write(data);
                dst.closeEntry();
            }
            dst.putNextEntry(new ZipEntry(WaCloneInfo.ASSET));
            dst.write(info.toJson());
            dst.closeEntry();
            if (info.icon == WaIcons.CUSTOM) {
                dst.putNextEntry(new ZipEntry(WaCloneInfo.ICON_ASSET));
                dst.write(customIcon);
                dst.closeEntry();
            }
        }

        KeyStore.PrivateKeyEntry key = signingKey();
        ApkSigner.SignerConfig signer = new ApkSigner.SignerConfig.Builder(
                "harness", key.getPrivateKey(),
                Collections.singletonList((X509Certificate) key.getCertificate())).build();
        try {
            new ApkSigner.Builder(Collections.singletonList(signer))
                    .setInputApk(unsigned)
                    .setOutputApk(out)
                    .setMinSdkVersion(31)
                    .setV1SigningEnabled(false)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setLibraryPageAlignmentBytes(PAGE_ALIGNMENT)
                    .build()
                    .sign();
        } finally {
            unsigned.delete();
        }

        PackageInfo parsed = context.getPackageManager().getPackageArchiveInfo(out.getPath(), 0);
        if (parsed == null || !newPackage.equals(parsed.packageName)) {
            throw new IOException("APK gerado não abre como " + newPackage
                    + (parsed != null ? " (lido como " + parsed.packageName + ")" : ""));
        }
    }

    /**
     * Whether copy N was signed by this install's clone key. A copy made by an earlier install of the main
     * harness (uninstalled since) carries a key that is gone, so Android refuses to update it.
     */
    public static boolean signedHere(Context context, int n) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(packageFor(n), PackageManager.GET_SIGNING_CERTIFICATES);
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (pi.signingInfo == null) return true;
            if (!store.containsAlias(KEY_ALIAS)) return false;
            byte[] ours = store.getCertificate(KEY_ALIAS).getEncoded();
            for (android.content.pm.Signature s : pi.signingInfo.getApkContentsSigners()) {
                if (java.util.Arrays.equals(s.toByteArray(), ours)) return true;
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    /** Path inside the APK of preset {@code icon}'s picture (res/drawable-nodpi*.../neon_NN.png). */
    private static String resourcePath(android.content.res.Resources res, int icon) throws Exception {
        android.util.TypedValue v = new android.util.TypedValue();
        res.getValue(com.wa.harness.R.drawable.class.getField(WaIcons.drawableName(icon)).getInt(null), v, true);
        return v.string.toString();
    }

    private static byte[] read(InputStream in) throws IOException {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = stream.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    /** One RSA key per device in AndroidKeyStore; its self-signed certificate signs every clone made here. */
    private static KeyStore.PrivateKeyEntry signingKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(KEY_ALIAS)) {
            Calendar end = Calendar.getInstance();
            end.add(Calendar.YEAR, 30);
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .setCertificateSubject(new X500Principal("CN=WA Harness clone"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotAfter(end.getTime())
                    .build());
            generator.generateKeyPair();
        }
        return (KeyStore.PrivateKeyEntry) store.getEntry(KEY_ALIAS, null);
    }
}
