package com.curamatrix.hsm.service;

import com.curamatrix.hsm.entity.BedAllocation;
import com.curamatrix.hsm.entity.Billing;
import com.curamatrix.hsm.entity.BillingItem;
import com.curamatrix.hsm.entity.IpdBillingPolicy;
import com.curamatrix.hsm.enums.BedStatus;
import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.enums.PaymentStatus;
import com.curamatrix.hsm.repository.BedAllocationRepository;
import com.curamatrix.hsm.repository.BillingItemRepository;
import com.curamatrix.hsm.repository.BillingRepository;
import com.curamatrix.hsm.repository.IpdBillingPolicyRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class BedChargeEngine {

    private final BedAllocationRepository bedAllocationRepository;
    private final BillingRepository billingRepository;
    private final BillingItemRepository billingItemRepository;
    private final IpdBillingPolicyRepository policyRepository;
    private final PlatformTransactionManager transactionManager;

    /**
     * Runs automatically at midnight every day.
     * Sweeps through all occupied beds, isolating each allocation in its own transaction
     * so one failure does not roll back other hospitals or patients.
     */
    @Scheduled(cron = "0 0 0 * * ?")
    public void runDailyBedChargeSweep() {
        log.info("Starting Daily Bed Charge Sweep...");
        List<Long> allocationIds = bedAllocationRepository.findAllByIsCurrentTrue()
                .stream().map(BedAllocation::getId).toList();
        int count = processAllocationIds(allocationIds);
        log.info("Daily Bed Charge Sweep completed. Billed {} active allocations.", count);
    }

    /**
     * Manual trigger for testing or admin override.
     */
    public int triggerManualSweep(Long tenantId) {
        log.info("Manual Bed Charge Sweep triggered for tenant {}", tenantId);
        List<Long> allocationIds = bedAllocationRepository.findAllByIsCurrentTrueAndTenantId(tenantId)
                .stream().map(BedAllocation::getId).toList();
        return processAllocationIds(allocationIds);
    }

    private int processAllocationIds(List<Long> allocationIds) {
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        txTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        int count = 0;
        LocalDate today = LocalDate.now();
        for (Long allocationId : allocationIds) {
            try {
                Boolean billed = txTemplate.execute(status -> processSingleAllocation(allocationId, today));
                if (Boolean.TRUE.equals(billed)) {
                    count++;
                }
            } catch (Exception ex) {
                log.error("BedChargeEngine failed for allocation {}: {}", allocationId, ex.getMessage(), ex);
            }
        }
        return count;
    }

    private boolean processSingleAllocation(Long allocationId, LocalDate today) {
        BedAllocation allocation = bedAllocationRepository.findById(allocationId).orElse(null);
        if (allocation == null || !Boolean.TRUE.equals(allocation.getIsCurrent())
                || allocation.getAdmission() == null || allocation.getBed().getStatus() != BedStatus.OCCUPIED) {
            return false;
        }

        Billing runningBill = billingRepository.findByIpdAdmissionIdAndTenantId(
                allocation.getAdmission().getId(), allocation.getTenantId()).orElse(null);
        if (runningBill == null || runningBill.getPaymentStatus() == PaymentStatus.PAID) {
            log.warn("Skipping charge for Admission {}, no open running bill found.", allocation.getAdmission().getId());
            return false;
        }

        // Lock the running bill before mutating items/totals
        runningBill = billingRepository.findByIdAndTenantIdForUpdate(runningBill.getId(), allocation.getTenantId())
                .orElse(runningBill);

        // Idempotency guard: check both unique idempotencyKey and description date marker
        String dateMarker = today.toString();
        String idempKey = "BED:" + allocation.getTenantId() + ":" + allocation.getAdmission().getId() + ":" + dateMarker;
        if (billingItemRepository.findByIdempotencyKey(idempKey).isPresent()) {
            log.debug("Bed charge already posted (idempotencyKey={})", idempKey);
            return false;
        }
        boolean alreadyBilledToday = runningBill.getItems().stream()
                .filter(i -> !Boolean.TRUE.equals(i.getReversed()))
                .anyMatch(item -> (item.getItemType() == BillingItemType.BED_CHARGE || item.getItemType() == BillingItemType.ICU_CHARGE)
                        && item.getDescription() != null
                        && item.getDescription().contains(dateMarker));
        if (alreadyBilledToday) {
            log.debug("Bed charge already billed for Admission {} on {}", allocation.getAdmission().getId(), dateMarker);
            return false;
        }

        BigDecimal dailyPrice = allocation.getDailyPriceAtTime();
        if (dailyPrice == null || dailyPrice.compareTo(BigDecimal.ZERO) <= 0) {
            log.warn("No bed charge snapshot for Allocation {}, skipping.", allocation.getId());
            return false;
        }

        long stayDays = 1;
        if (allocation.getAdmission().getAdmissionTime() != null) {
            stayDays = java.time.temporal.ChronoUnit.DAYS.between(
                    allocation.getAdmission().getAdmissionTime().toLocalDate(), today) + 1;
            if (stayDays < 1) stayDays = 1;
        }

        BillingItemType itemType = (allocation.getBed().getRoom().getRoomType() == com.curamatrix.hsm.enums.BedType.ICU
                || allocation.getBed().getRoom().getRoomType() == com.curamatrix.hsm.enums.BedType.NICU)
                ? BillingItemType.ICU_CHARGE : BillingItemType.BED_CHARGE;

        BillingItem chargeItem = BillingItem.builder()
                .description("Bed Charge - " + allocation.getBed().getBedNumber() + " (Day " + stayDays + " - " + dateMarker + ")")
                .amount(dailyPrice)
                .quantity(1)
                .itemType(itemType)
                .idempotencyKey(idempKey)
                .sourceModule("BED_ENGINE")
                .sourceRefId(String.valueOf(allocation.getId()))
                .createdByName("BedChargeEngine")
                .billing(runningBill)
                .build();

        runningBill.getItems().add(chargeItem);
        BigDecimal addedTotal = dailyPrice;

        // Optional auto-posted Nursing & Diet charges driven by hospital policy
        IpdBillingPolicy policy = policyRepository.findByTenantId(allocation.getTenantId()).orElse(null);
        if (policy != null && Boolean.TRUE.equals(policy.getAutoPostNursingCharge())
                && allocation.getNursingChargeAtTime() != null
                && allocation.getNursingChargeAtTime().compareTo(BigDecimal.ZERO) > 0) {
            String nKey = "NURS:" + allocation.getTenantId() + ":" + allocation.getAdmission().getId() + ":" + dateMarker;
            if (billingItemRepository.findByIdempotencyKey(nKey).isEmpty()) {
                runningBill.getItems().add(BillingItem.builder()
                        .description("Daily Nursing Charge (Day " + stayDays + " - " + dateMarker + ")")
                        .amount(allocation.getNursingChargeAtTime())
                        .quantity(1)
                        .itemType(BillingItemType.NURSING_CHARGE)
                        .idempotencyKey(nKey)
                        .sourceModule("BED_ENGINE")
                        .createdByName("BedChargeEngine")
                        .billing(runningBill)
                        .build());
                addedTotal = addedTotal.add(allocation.getNursingChargeAtTime());
            }
        }
        if (policy != null && Boolean.TRUE.equals(policy.getAutoPostDietCharge())
                && allocation.getDietChargeAtTime() != null
                && allocation.getDietChargeAtTime().compareTo(BigDecimal.ZERO) > 0) {
            String dKey = "DIET:" + allocation.getTenantId() + ":" + allocation.getAdmission().getId() + ":" + dateMarker;
            if (billingItemRepository.findByIdempotencyKey(dKey).isEmpty()) {
                runningBill.getItems().add(BillingItem.builder()
                        .description("Daily Diet Charge (Day " + stayDays + " - " + dateMarker + ")")
                        .amount(allocation.getDietChargeAtTime())
                        .quantity(1)
                        .itemType(BillingItemType.DIET_CHARGE)
                        .idempotencyKey(dKey)
                        .sourceModule("BED_ENGINE")
                        .createdByName("BedChargeEngine")
                        .billing(runningBill)
                        .build());
                addedTotal = addedTotal.add(allocation.getDietChargeAtTime());
            }
        }

        BigDecimal newTotal = runningBill.getTotalAmount().add(addedTotal);
        runningBill.setTotalAmount(newTotal);

        BigDecimal discount = runningBill.getDiscount() != null ? runningBill.getDiscount() : BigDecimal.ZERO;
        BigDecimal tax = runningBill.getTax() != null ? runningBill.getTax() : BigDecimal.ZERO;
        BigDecimal netAmount = newTotal.subtract(discount).add(tax);
        runningBill.setNetAmount(netAmount);

        billingRepository.save(runningBill);
        log.info("Added Bed Charge {} (Day {}) to Admission {}", dailyPrice, stayDays, allocation.getAdmission().getId());
        return true;
    }
}
