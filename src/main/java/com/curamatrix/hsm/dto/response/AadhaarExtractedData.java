package com.curamatrix.hsm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Privacy-minimized demographic fields extracted from an Aadhaar Secure QR or OCR fallback.
 *
 * STRICT PRIVACY: This DTO intentionally excludes Aadhaar number (12-digit / VID),
 * biometric data, raw QR payloads, reference IDs, and original document images.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AadhaarExtractedData {

    private String fullName;
    private String firstName;
    private String lastName;

    /** Normalized ISO date YYYY-MM-DD when full DOB is present; null when only year is available. */
    private String dateOfBirth;
    private Integer yearOfBirth;

    /** MALE | FEMALE | OTHER */
    private String gender;

    /** Guardian / Care-Of name extracted from C/O, S/O, D/O, W/O (without relationship clutter where safe). */
    private String guardianName;

    private String address;

    /**
     * VERIFIED_SECURE_QR      - UIDAI Secure QR RSA-SHA256 signature cryptographically verified
     * UNVERIFIED_CERT_MISSING - Secure QR decoded, but UIDAI public certificate is not configured
     * INVALID_SIGNATURE       - Secure QR signature verification FAILED (do not trust)
     * UNVERIFIED_LEGACY_XML   - Legacy unsigned XML QR decoded (no cryptographic authenticity)
     * UNVERIFIED_OCR          - Extracted via OCR fallback (always unverified)
     */
    private String verificationStatus;

    private boolean signatureVerified;

    /** SECURE_QR | LEGACY_XML_QR | OCR */
    private String source;

    private String warningMessage;

    /** Split a full name into firstName and lastName matching PatientRequest constraints. */
    public static String[] splitName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return new String[]{"", ""};
        }
        String cleaned = fullName.trim().replaceAll("\\s+", " ");
        int idx = cleaned.indexOf(' ');
        if (idx < 0) {
            return new String[]{cleaned, ""};
        }
        return new String[]{cleaned.substring(0, idx).trim(), cleaned.substring(idx + 1).trim()};
    }
}
