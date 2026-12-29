package com.curamatrix.hsm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Status snapshot for an ephemeral, single-use mobile-to-desktop Aadhaar scan session.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AadhaarScanSessionResponse {

    private String token;

    /** WAITING_MOBILE | PROCESSING | READY | CONSUMED | EXPIRED | FAILED */
    private String status;

    private Instant expiresAt;
    private String hospitalName;
    private boolean consentRecorded;

    /** Only populated once via the authenticated desktop consume endpoint. */
    private AadhaarExtractedData extractedData;

    private String errorMessage;
}
