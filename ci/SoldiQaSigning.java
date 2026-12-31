// Android's SDK constructs and verifies the APK v2 signature. Only its public signing
// request and detached response cross the runner boundary, never the APK or a key.
import com.android.apksig.ApkSigner;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;

public final class SoldiQaSigning {
    private static Path request;
    private static Path response;

    // A non-exporting JCA key handle. It can only request a detached QA signature.
    public static final class Handle implements PrivateKey {
        public String getAlgorithm() { return "RSA"; }
        public String getFormat() { return null; }
        public byte[] getEncoded() { return null; }
    }

    private static final class RequestReady extends RuntimeException {}

    public static final class Detached extends SignatureSpi {
        private final ByteArrayOutputStream data = new ByteArrayOutputStream();

        @Override protected void engineInitSign(PrivateKey key) throws InvalidKeyException {
            if (!(key instanceof Handle)) throw new InvalidKeyException();
            data.reset();
        }

        @Override protected void engineInitVerify(PublicKey key) throws InvalidKeyException {
            throw new InvalidKeyException("Use the standard verification provider");
        }

        @Override protected void engineUpdate(byte b) { data.write(b); }
        @Override protected void engineUpdate(byte[] bytes, int off, int len) {
            data.write(bytes, off, len);
        }

        @Override protected byte[] engineSign() throws SignatureException {
            try {
                if (response == null) {
                    Files.write(request, data.toByteArray());
                    throw new RequestReady();
                }
                if (!Arrays.equals(Files.readAllBytes(request), data.toByteArray())) {
                    throw new SignatureException("The Android signing request changed");
                }
                return Files.readAllBytes(response);
            } catch (IOException e) {
                throw new SignatureException(e);
            }
        }

        @Override protected boolean engineVerify(byte[] signature) {
            throw new UnsupportedOperationException();
        }
        @Override protected void engineSetParameter(String name, Object value) {
            throw new UnsupportedOperationException();
        }
        @Override protected Object engineGetParameter(String name) {
            throw new UnsupportedOperationException();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4 && args.length != 5) throw new IllegalArgumentException();
        var provider = new Provider("SoldiQA", "1.0", "App Links QA signature only") {};
        provider.put("Signature.SHA256withRSA", Detached.class.getName());
        provider.put("Signature.SHA256withRSA SupportedKeyClasses", Handle.class.getName());
        Security.insertProviderAt(provider, 1);
        X509Certificate cert;
        try (var stream = Files.newInputStream(Path.of(args[0]))) {
            cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(stream);
        }
        cert.checkValidity();
        request = Path.of(args[3]);
        response = args.length == 5 ? Path.of(args[4]) : null;
        var signer = new ApkSigner.SignerConfig.Builder("SOLDIQA", new Handle(), List.of(cert)).build();
        var apk = new ApkSigner.Builder(List.of(signer))
                .setInputApk(new File(args[1])).setOutputApk(new File(args[2]))
                .setV1SigningEnabled(false).setV2SigningEnabled(true)
                .setV3SigningEnabled(false).setV4SigningEnabled(false)
                .setOtherSignersSignaturesPreserved(false).build();
        try {
            apk.sign();
            if (response == null) throw new SignatureException("Missing signing request");
        } catch (RequestReady ready) {
            if (response != null || !Files.isRegularFile(request)) throw ready;
        }
    }
}
