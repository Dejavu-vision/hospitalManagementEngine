package com.curamatrix.hsm.service;

import com.curamatrix.hsm.dto.response.AadhaarExtractedData;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Spec-compliant UIDAI Aadhaar Secure QR (V1/V2/V3/V4) decoder and RSA-SHA256 signature verifier,
 * plus XXE-safe legacy unsigned XML QR fallback.
 *
 * SECURITY & PRIVACY:
 *  - Never logs or returns the Aadhaar number, reference ID, raw QR payload, or photo bytes.
 *  - Zeroes temporary byte buffers containing decoded QR payloads before returning.
 *  - Never fakes verification: if the official UIDAI X.509 public certificate is not configured,
 *    returns UNVERIFIED_CERT_MISSING with signatureVerified=false.
 *  - Enforces a 64 KB decompression cap to protect against gzip bombs.
 */
@Slf4j
@Component
public class AadhaarSecureQrDecoder {

    private static final int SIGNATURE_LENGTH_BYTES = 256; // RSA-2048
    private static final int MAX_DECOMPRESSED_BYTES = 64 * 1024;
    private static final Pattern NUMERIC_ONLY = Pattern.compile("^\\d{100,}$");
    private static final Pattern DOB_DMY = Pattern.compile("^(\\d{1,2})[-/](\\d{1,2})[-/](\\d{4})$");
    private static final Pattern DOB_YMD = Pattern.compile("^(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})$");
    private static final Pattern YEAR_ONLY = Pattern.compile("^(\\d{4})$");

    @Value("${aadhaar.uidai.public-cert-path:}")
    private String configuredCertPath;

    private volatile PublicKey uidaiPublicKey;
    private volatile String certSource = "NONE";

    @PostConstruct
    public void init() {
        loadUidaiPublicKey();
    }

    private void loadUidaiPublicKey() {
        try {
            if (configuredCertPath != null && !configuredCertPath.isBlank()) {
                Path p = Path.of(configuredCertPath.trim());
                if (Files.isRegularFile(p)) {
                    try (InputStream is = Files.newInputStream(p)) {
                        uidaiPublicKey = parseCertificatePublicKey(is);
                        certSource = "FILE:" + p.getFileName();
                        log.info("UIDAI Secure QR public certificate loaded from {}", p.getFileName());
                        return;
                    }
                }
                log.warn("Configured aadhaar.uidai.public-cert-path does not exist: {}", configuredCertPath);
            }
            ClassPathResource res = new ClassPathResource("certs/uidai_offline_publickey.cer");
            if (res.exists()) {
                try (InputStream is = res.getInputStream()) {
                    uidaiPublicKey = parseCertificatePublicKey(is);
                    certSource = "CLASSPATH";
                    log.info("UIDAI Secure QR public certificate loaded from classpath.");
                    return;
                }
            }
            log.info("No UIDAI public certificate configured. Secure QR payloads will decode as UNVERIFIED_CERT_MISSING.");
        } catch (Exception e) {
            log.error("Failed to load UIDAI public certificate: {}", e.getMessage());
            uidaiPublicKey = null;
            certSource = "ERROR";
        }
    }

    private PublicKey parseCertificatePublicKey(InputStream is) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate cert = (X509Certificate) cf.generateCertificate(is);
        return cert.getPublicKey();
    }

    public boolean isCertificateConfigured() {
        return uidaiPublicKey != null;
    }

    public String getCertificateSource() {
        return certSource;
    }

    /**
     * Decodes either a UIDAI Secure QR numeric payload or a legacy XML Aadhaar QR payload.
     */
    public AadhaarExtractedData decodeAndVerify(String rawPayload) {
        if (rawPayload == null || rawPayload.isBlank()) {
            throw new IllegalArgumentException("Empty QR payload.");
        }
        String trimmed = rawPayload.trim();
        if (trimmed.startsWith("<?xml") || trimmed.startsWith("<PrintLetterBarcodeData")) {
            return decodeLegacyXml(trimmed);
        }
        if (NUMERIC_ONLY.matcher(trimmed).matches()) {
            return decodeSecureQrNumeric(trimmed);
        }
        throw new IllegalArgumentException(
                "Unrecognized QR format. Scan the Aadhaar Secure QR code on the card/e-Aadhaar or use OCR fallback."
        );
    }

    private AadhaarExtractedData decodeSecureQrNumeric(String numericPayload) {
        byte[] compressedBytes = null;
        byte[] decompressed = null;
        try {
            BigInteger bigInt = new BigInteger(numericPayload);
            compressedBytes = toUnsignedByteArray(bigInt);
            decompressed = gunzipBounded(compressedBytes, MAX_DECOMPRESSED_BYTES);

            if (decompressed.length <= SIGNATURE_LENGTH_BYTES + 10) {
                throw new IllegalArgumentException("Invalid Aadhaar Secure QR payload length.");
            }

            int signedLength = decompressed.length - SIGNATURE_LENGTH_BYTES;
            byte[] signedData = Arrays.copyOfRange(decompressed, 0, signedLength);
            byte[] signatureBytes = Arrays.copyOfRange(decompressed, signedLength, decompressed.length);

            boolean verified = false;
            String verificationStatus;
            String warningMessage = null;

            PublicKey key = this.uidaiPublicKey;
            if (key == null) {
                verificationStatus = "UNVERIFIED_CERT_MISSING";
                warningMessage = "Secure QR decoded, but the official UIDAI public certificate is not configured on this server. Digital signature was NOT verified — verify details against the physical card.";
            } else {
                try {
                    Signature sig = Signature.getInstance("SHA256withRSA");
                    sig.initVerify(key);
                    sig.update(signedData);
                    verified = sig.verify(signatureBytes);
                } catch (Exception ex) {
                    log.warn("Aadhaar Secure QR signature check error: {}", ex.getMessage());
                    verified = false;
                }
                if (verified) {
                    verificationStatus = "VERIFIED_SECURE_QR";
                } else {
                    verificationStatus = "INVALID_SIGNATURE";
                    warningMessage = "Digital signature verification FAILED for this QR code. Do NOT rely on this data without physically inspecting the ID.";
                }
            }

            // Parse delimiter (0xFF = -1 signed byte) fields per UIDAI Secure QR spec.
            // V2/V3/V4 start with "V2"/"V3"/"V4" (or numeric email/mobile indicator in V1).
            List<String> fields = splitByDelimiter(signedData, (byte) 0xFF, 20);
            int offset = 0;
            String first = fields.isEmpty() ? "" : fields.get(0);
            if (first.matches("^V\\d+$")) {
                // V2/V3/V4 header: [0]=version, [1]=emailMobileIndicator, [2]=referenceId (DISCARD!), [3]=name...
                offset = 2;
            } else {
                // V1 header: [0]=emailMobileIndicator, [1]=referenceId (DISCARD!), [2]=name...
                offset = 1;
            }
            // fields.get(offset) is Reference ID / last-4 Aadhaar digits -> intentionally DISCARDED!
            String name = fieldAt(fields, offset + 1);
            String dobRaw = fieldAt(fields, offset + 2);
            String genderRaw = fieldAt(fields, offset + 3);
            String careOf = fieldAt(fields, offset + 4);
            String district = fieldAt(fields, offset + 5);
            String landmark = fieldAt(fields, offset + 6);
            String house = fieldAt(fields, offset + 7);
            String location = fieldAt(fields, offset + 8);
            String pincode = fieldAt(fields, offset + 9);
            String postOffice = fieldAt(fields, offset + 10);
            String state = fieldAt(fields, offset + 11);
            String street = fieldAt(fields, offset + 12);
            String subDistrict = fieldAt(fields, offset + 13);
            String vtc = fieldAt(fields, offset + 14);

            // Scrub signedData containing reference ID immediately
            Arrays.fill(signedData, (byte) 0);
            Arrays.fill(signatureBytes, (byte) 0);

            String[] parts = AadhaarExtractedData.splitName(name);
            ParsedDob dob = parseDob(dobRaw);
            String address = joinAddress(house, street, landmark, location, vtc, postOffice, subDistrict, district, state, pincode);

            return AadhaarExtractedData.builder()
                    .fullName(cleanText(name))
                    .firstName(parts[0])
                    .lastName(parts[1])
                    .dateOfBirth(dob.isoDate)
                    .yearOfBirth(dob.year)
                    .gender(normalizeGender(genderRaw))
                    .guardianName(cleanGuardian(careOf))
                    .address(address)
                    .verificationStatus(verificationStatus)
                    .signatureVerified(verified)
                    .source("SECURE_QR")
                    .warningMessage(warningMessage)
                    .build();
        } finally {
            if (compressedBytes != null) Arrays.fill(compressedBytes, (byte) 0);
            if (decompressed != null) Arrays.fill(decompressed, (byte) 0);
        }
    }

    private AadhaarExtractedData decodeLegacyXml(String xml) {
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            // Strict XXE protection
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setXIncludeAware(false);
            dbf.setExpandEntityReferences(false);

            Document doc = dbf.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            Element el = doc.getDocumentElement();
            if (el == null) {
                throw new IllegalArgumentException("Invalid legacy XML QR.");
            }
            // Note: attribute "uid" is intentionally NEVER read or returned!
            String name = el.getAttribute("name");
            String dobRaw = el.getAttribute("dob");
            String yobRaw = el.getAttribute("yob");
            String genderRaw = el.getAttribute("gender");
            String co = el.getAttribute("co");
            String address = joinAddress(
                    el.getAttribute("house"),
                    el.getAttribute("street"),
                    el.getAttribute("lm"),
                    el.getAttribute("loc"),
                    el.getAttribute("vtc"),
                    el.getAttribute("po"),
                    el.getAttribute("subdist"),
                    el.getAttribute("dist"),
                    el.getAttribute("state"),
                    el.getAttribute("pc")
            );
            String[] parts = AadhaarExtractedData.splitName(name);
            ParsedDob dob = parseDob(dobRaw);
            if (dob.year == null && yobRaw != null && YEAR_ONLY.matcher(yobRaw.trim()).matches()) {
                dob = new ParsedDob(null, Integer.parseInt(yobRaw.trim()));
            }
            return AadhaarExtractedData.builder()
                    .fullName(cleanText(name))
                    .firstName(parts[0])
                    .lastName(parts[1])
                    .dateOfBirth(dob.isoDate)
                    .yearOfBirth(dob.year)
                    .gender(normalizeGender(genderRaw))
                    .guardianName(cleanGuardian(co))
                    .address(address)
                    .verificationStatus("UNVERIFIED_LEGACY_XML")
                    .signatureVerified(false)
                    .source("LEGACY_XML_QR")
                    .warningMessage("Legacy unsigned Aadhaar XML QR decoded. This format has NO digital signature — verify against the physical card before registering.")
                    .build();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not parse Aadhaar XML QR payload.");
        }
    }

    private byte[] toUnsignedByteArray(BigInteger bigInt) {
        byte[] raw = bigInt.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            byte[] stripped = Arrays.copyOfRange(raw, 1, raw.length);
            Arrays.fill(raw, (byte) 0);
            return stripped;
        }
        return raw;
    }

    private byte[] gunzipBounded(byte[] compressed, int maxBytes) {
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = gis.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IllegalArgumentException("QR payload exceeds safe decompression limit.");
                }
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to decompress Aadhaar Secure QR data.");
        }
    }

    private List<String> splitByDelimiter(byte[] data, byte delimiter, int maxFields) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < data.length && out.size() < maxFields; i++) {
            if (data[i] == delimiter) {
                out.add(new String(data, start, i - start, StandardCharsets.ISO_8859_1).trim());
                start = i + 1;
            }
        }
        if (out.size() < maxFields && start < data.length) {
            out.add(new String(data, start, data.length - start, StandardCharsets.ISO_8859_1).trim());
        }
        return out;
    }

    private String fieldAt(List<String> fields, int index) {
        if (index < 0 || index >= fields.size()) return "";
        return cleanText(fields.get(index));
    }

    private String cleanText(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("\\s+", " ");
    }

    private String cleanGuardian(String co) {
        String c = cleanText(co);
        if (c.isEmpty()) return "";
        // Strip leading "C/O:", "S/O ", "D/O:", "W/O " prefix cleanly
        return c.replaceFirst("^(?:C/O|S/O|D/O|W/O|CO|SO|DO|WO)\\s*[:.]?\\s*", "").trim();
    }

    private String normalizeGender(String g) {
        if (g == null || g.isBlank()) return "";
        String u = g.trim().toUpperCase();
        if (u.startsWith("M")) return "MALE";
        if (u.startsWith("F")) return "FEMALE";
        if (u.startsWith("T") || u.startsWith("O")) return "OTHER";
        return "";
    }

    private record ParsedDob(String isoDate, Integer year) {}

    private ParsedDob parseDob(String raw) {
        String c = cleanText(raw);
        if (c.isEmpty()) return new ParsedDob(null, null);
        Matcher mDmy = DOB_DMY.matcher(c);
        if (mDmy.matches()) {
            int d = Integer.parseInt(mDmy.group(1));
            int m = Integer.parseInt(mDmy.group(2));
            int y = Integer.parseInt(mDmy.group(3));
            if (m >= 1 && m <= 12 && d >= 1 && d <= 31 && y >= 1900 && y <= 2100) {
                return new ParsedDob(String.format("%04d-%02d-%02d", y, m, d), y);
            }
        }
        Matcher mYmd = DOB_YMD.matcher(c);
        if (mYmd.matches()) {
            int y = Integer.parseInt(mYmd.group(1));
            int m = Integer.parseInt(mYmd.group(2));
            int d = Integer.parseInt(mYmd.group(3));
            if (m >= 1 && m <= 12 && d >= 1 && d <= 31 && y >= 1900 && y <= 2100) {
                return new ParsedDob(String.format("%04d-%02d-%02d", y, m, d), y);
            }
        }
        Matcher mY = YEAR_ONLY.matcher(c);
        if (mY.matches()) {
            int y = Integer.parseInt(mY.group(1));
            if (y >= 1900 && y <= 2100) {
                return new ParsedDob(null, y);
            }
        }
        return new ParsedDob(null, null);
    }

    private String joinAddress(String... parts) {
        List<String> nonEmpty = new ArrayList<>();
        for (String p : parts) {
            String c = cleanText(p);
            if (!c.isEmpty() && !nonEmpty.contains(c)) {
                nonEmpty.add(c);
            }
        }
        return String.join(", ", nonEmpty);
    }
}
