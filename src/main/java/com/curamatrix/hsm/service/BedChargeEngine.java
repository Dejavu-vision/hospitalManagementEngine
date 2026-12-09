package com.curamatrix.hsm.service;

import com.curamatrix.hsm.entity.BedAllocation;
import com.curamatrix.hsm.entity.Billing;
import com.curamatrix.hsm.entity.BillingItem;
import com.curamatrix.hsm.enums.BedStatus;
import com.curamatrix.hsm.enums.BillingItemType;
import com.curamatrix.hsm.enums.PaymentStatus;
import com.curamatrix.hsm.repository.BedAllocationRepository;
import com.curamatrix.hsm.repository.BillingRepository;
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

        // Idempotency guard: skip if today's bed charge was already posted for this date
        String dateMarker = today.toString();
        boolean alreadyBilledToday = runningBill.getItems().stream()
                .anyMatch(item -> item.getItemType() == BillingItemType.BED_CHARGE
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

        BillingItem chargeItem = BillingItem.builder()
                .description("Bed Charge - " + allocation.getBed().getBedNumber() + " (Day " + stayDays + " - " + dateMarker + ")")
                .amount(dailyPrice)
                .quantity(1)
                .itemType(BillingItemType.BED_CHARGE)
                .billing(runningBill)
                .build();

        runningBill.getItems().add(chargeItem);

        BigDecimal newTotal = runningBill.getTotalAmount().add(dailyPrice);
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
