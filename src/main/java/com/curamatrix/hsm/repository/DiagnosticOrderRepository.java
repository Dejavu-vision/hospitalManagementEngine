package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.DiagnosticOrder;
import com.curamatrix.hsm.enums.DiagnosticDomain;
import com.curamatrix.hsm.enums.DiagnosticOrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface DiagnosticOrderRepository extends JpaRepository<DiagnosticOrder, Long> {
    Optional<DiagnosticOrder> findByIdAndTenantId(Long id, Long tenantId);
    List<DiagnosticOrder> findByTenantIdAndPatientIdOrderByOrderedAtDesc(Long tenantId, Long patientId);
    List<DiagnosticOrder> findByTenantIdOrderByOrderedAtDesc(Long tenantId);

    @Query("""
        SELECT o FROM DiagnosticOrder o
        WHERE o.tenantId = :tenantId
        AND (:domain IS NULL OR o.domain = :domain)
        AND (:status IS NULL OR o.status = :status)
        AND (:patientId IS NULL OR o.patient.id = :patientId)
        AND (:appointmentId IS NULL OR o.appointment.id = :appointmentId)
        AND (:ipdAdmissionId IS NULL OR o.ipdAdmission.id = :ipdAdmissionId)
        ORDER BY o.orderedAt DESC
        """)
    List<DiagnosticOrder> listFiltered(@Param("tenantId") Long tenantId,
                                       @Param("domain") DiagnosticDomain domain,
                                       @Param("status") DiagnosticOrderStatus status,
                                       @Param("patientId") Long patientId,
                                       @Param("appointmentId") Long appointmentId,
                                       @Param("ipdAdmissionId") Long ipdAdmissionId);

    long countByTenantId(Long tenantId);
    boolean existsByServiceIdAndTenantId(Long serviceId, Long tenantId);
}
