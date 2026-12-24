package com.curamatrix.hsm.enums;

public enum BillingItemType {
    // ── OPD ──────────────────────────────────────────────────────────────────
    CONSULTATION,
    REGISTRATION,

    // ── Diagnostics ───────────────────────────────────────────────────────────
    LAB,
    RADIOLOGY,

    // ── Pharmacy ─────────────────────────────────────────────────────────────
    MEDICINE,

    // ── Procedures / Surgery ─────────────────────────────────────────────────
    PROCEDURE,
    SURGERY,
    OT_CHARGE,
    ANAESTHESIA,

    // ── IPD Daily Charges (auto-posted by BedChargeEngine) ───────────────────
    BED_CHARGE,
    ICU_CHARGE,
    NURSING_CHARGE,
    DIET_CHARGE,

    // ── IPD Clinical & Ancillary ─────────────────────────────────────────────
    IPD_CONSULTATION,
    PHYSIOTHERAPY,
    CONSUMABLE,
    EQUIPMENT,
    AMBULANCE,
    PACKAGE,

    // ── Financial ────────────────────────────────────────────────────────────
    DEPOSIT,
    REFUND,
    INSURANCE_ADJUSTMENT,

    // ── Miscellaneous ────────────────────────────────────────────────────────
    OTHER
}
