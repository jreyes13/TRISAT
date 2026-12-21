import eu.europa.esig.dss.crl.CRLUtils;
import eu.europa.esig.dss.enumerations.RevocationOrigin;
import eu.europa.esig.dss.model.FileDocument;
import eu.europa.esig.dss.spi.DSSUtils;
import eu.europa.esig.dss.spi.validation.CommonCertificateVerifier;
import eu.europa.esig.dss.spi.x509.CommonTrustedCertificateSource;
import eu.europa.esig.dss.spi.x509.revocation.crl.CRLToken;
import eu.europa.esig.dss.validation.SignedDocumentValidator;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;

/**
 * Validates signed certificates with the European Commission's DSS library, on this computer only (audit F15): no AIA,
 * CRL or OCSP requests are made, and no file leaves it. Arguments: a folder with the root certificates to trust (.crt)
 * and the revocation lists (.crl) to use, then the PDFs. Each DSS report is written next to its PDF.
 */
public class DssCheck {
    public static void main(String[] args) throws Exception {
        var trusted = new CommonTrustedCertificateSource();
        var crls = new ArrayList<byte[]>();
        for (File f : new File(args[0]).listFiles()) {
            if (f.getName().endsWith(".crt")) trusted.addCertificate(DSSUtils.loadCertificate(f));
            if (f.getName().endsWith(".crl")) crls.add(Files.readAllBytes(f.toPath()));
        }
        for (int i = 1; i < args.length; i++) {
            var verifier = new CommonCertificateVerifier();
            verifier.setTrustedCertSources(trusted);
            verifier.setAIASource(null);
            verifier.setOcspSource(null);
            verifier.setCrlSource((certificate, issuer) -> {
                for (byte[] bytes : crls) {
                    try {
                        var validity = CRLUtils.buildCRLValidity(CRLUtils.buildCRLBinary(bytes), issuer);
                        if (!validity.isValid()) continue; // another authority's list
                        var token = new CRLToken(certificate, validity);
                        token.setExternalOrigin(RevocationOrigin.EXTERNAL);
                        return token;
                    } catch (IOException e) {
                        System.err.println("Unreadable revocation list: " + e.getMessage());
                    }
                }
                return null;
            });
            var validator = SignedDocumentValidator.fromDocument(new FileDocument(new File(args[i])));
            validator.setCertificateVerifier(verifier);
            var reports = validator.validateDocument();
            var simple = reports.getSimpleReport();
            System.out.println(args[i]);
            for (String id : simple.getSignatureIdList()) {
                System.out.println("  profile    " + simple.getSignatureFormat(id));
                System.out.println("  result     " + simple.getIndication(id) + (simple.getSubIndication(id) == null ? "" : " / " + simple.getSubIndication(id)));
                System.out.println("  time       " + (simple.getSignatureTimestamps(id).isEmpty() ? "no timestamp: only the signer's own clock"
                        : simple.getSignatureTimestamps(id).stream().map(t -> "timestamp " + t.getIndication()).toList() + " " + simple.getBestSignatureTime(id)));
                simple.getAdESValidationErrors(id).forEach(m -> System.out.println("  error      " + m.getValue()));
            }
            Files.writeString(new File(args[i] + ".dss.xml").toPath(), reports.getXmlSimpleReport());
        }
    }
}
