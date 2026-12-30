import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.List;

/**
 * Signs a release APK on the owner's machine with Google's apksig library.
 * java -cp apksig.jar tools/Sign.java KEY_FOLDER unsigned.apk signed.apk
 * KEY_FOLDER holds raff-release.p12 and password.txt. Neither may ever enter this repository.
 */
class Sign {
    public static void main(String[] args) throws Exception {
        Path folder = Path.of(args[0]);
        char[] password = Files.readString(folder.resolve("password.txt")).strip().toCharArray();
        KeyStore keys = KeyStore.getInstance(folder.resolve("raff-release.p12").toFile(), password);
        X509Certificate cert = (X509Certificate) keys.getCertificate("raff");
        String print = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
        if (!print.equals(Files.readString(Path.of("release-cert.sha256")).strip())) throw new IllegalStateException("not RAFF's release key");
        var signer = new ApkSigner.SignerConfig.Builder("raff", (PrivateKey) keys.getKey("raff", password), List.of(cert)).build();
        File out = new File(args[2]);
        new ApkSigner.Builder(List.of(signer)).setInputApk(new File(args[1])).setOutputApk(out)
            .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true).build().sign();
        var result = new ApkVerifier.Builder(out).build().verify();
        System.out.println("verified=" + result.isVerified() + " v2=" + result.isVerifiedUsingV2Scheme() + " v3=" + result.isVerifiedUsingV3Scheme()
            + " cert=" + print + " errors=" + result.getErrors());
        if (!result.isVerified()) System.exit(1);
    }
}
