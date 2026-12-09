package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.response.*;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.BedStatus;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class IpdReceptionService {

    private final PatientRepository patientRepository;
    private final DoctorRepository doctorRepository;
    private final WardRepository wardRepository;
    private final RoomRepository roomRepository;
    private final BedRepository bedRepository;
    private final InsurancePolicyRepository insurancePolicyRepository;
    private final AppointmentRepository appointmentRepository;
    private final CatalogResolverService catalogResolver;

    /**
     * Single-call context loader for the IPD Admission Wizard Step 2.
     * Returns doctors, available beds (grouped by ward → room), patient insurance policies,
     * and recent OPD appointments (for OPD_CONVERT flow).
     */
    @Transactional(readOnly = true)
    public IpdBookingContextResponse getAdmissionContext(Long patientId) {
        Long tenantId = TenantContext.getTenantId();

        // Validate patient belongs to this tenant
        patientRepository.findByIdAndTenantId(patientId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient", "id", patientId));

        // 1. Doctors (1 query with JOIN FETCH user & department)
        List<DoctorSummary> doctors = doctorRepository.findWithUserAndDepartmentByTenantId(tenantId).stream()
                .map(this::mapDoctor)
                .collect(Collectors.toList());

        // 2. Wards → Rooms → Available Beds (3 flat queries instead of nested Ward * Room N+1)
        List<Ward> tenantWards = wardRepository.findByTenantId(tenantId);
        List<Room> tenantRooms = roomRepository.findByTenantId(tenantId);
        List<Bed> availableBeds = bedRepository.findByTenantIdAndStatus(tenantId, BedStatus.AVAILABLE);

        Map<Long, List<Room>> roomsByWard = tenantRooms.stream()
                .filter(r -> r.getWard() != null)
                .collect(Collectors.groupingBy(r -> r.getWard().getId()));
        Map<Long, List<Bed>> bedsByRoom = availableBeds.stream()
                .filter(b -> b.getRoom() != null)
                .collect(Collectors.groupingBy(b -> b.getRoom().getId()));
        Map<com.curamatrix.hsm.enums.BedType, BigDecimal> priceByRoomType = new java.util.EnumMap<>(com.curamatrix.hsm.enums.BedType.class);

        List<WardWithBedsResponse> wards = tenantWards.stream()
                .map(ward -> {
                    List<RoomWithBedsResponse> rooms = roomsByWard
                            .getOrDefault(ward.getId(), Collections.emptyList()).stream()
                            .map(room -> {
                                BigDecimal roomPrice = null;
                                if (room.getRoomType() != null) {
                                    roomPrice = priceByRoomType.computeIfAbsent(room.getRoomType(), rt -> {
                                        try {
                                            return catalogResolver.resolveBedCharge(rt, tenantId).getPrice();
                                        } catch (Exception e) {
                                            log.debug("No bed charge configured for room type {}: {}", rt, e.getMessage());
                                            return null;
                                        }
                                    });
                                }
                                final BigDecimal dailyPrice = roomPrice;
                                List<AvailableBedSummaryResponse> beds = bedsByRoom
                                        .getOrDefault(room.getId(), Collections.emptyList()).stream()
                                        .map(bed -> AvailableBedSummaryResponse.builder()
                                                .bedId(bed.getId())
                                                .bedNumber(bed.getBedNumber())
                                                .status(bed.getStatus())
                                                .dailyPrice(dailyPrice)
                                                .build())
                                        .collect(Collectors.toList());
                                return RoomWithBedsResponse.builder()
                                        .roomId(room.getId())
                                        .roomNumber(room.getRoomNumber())
                                        .roomType(room.getRoomType())
                                        .amenities(room.getAmenities())
                                        .beds(beds)
                                        .build();
                            })
                            .collect(Collectors.toList());
                    return WardWithBedsResponse.builder()
                            .wardId(ward.getId())
                            .wardName(ward.getName())
                            .floor(ward.getFloor())
                            .rooms(rooms)
                            .build();
                })
                .collect(Collectors.toList());

        // 3. Patient insurance policies
        List<PolicySummaryResponse> policies = insurancePolicyRepository
                .findByPatientIdAndTenantId(patientId, tenantId).stream()
                .map(policy -> PolicySummaryResponse.builder()
                        .policyId(policy.getId())
                        .payerId(policy.getPayer() != null ? policy.getPayer().getId() : null)
                        .payerName(policy.getPayer() != null ? policy.getPayer().getInsurerName() : null)
                        .tpaName(policy.getPayer() != null ? policy.getPayer().getTpaName() : null)
                        .policyNumber(policy.getPolicyNumber())
                        .policyType(policy.getPolicyType() != null ? policy.getPolicyType().name() : null)
                        .sumInsured(policy.getSumInsured())
                        .build())
                .collect(Collectors.toList());

        // 4. Recent OPD appointments (last 5) for OPD_CONVERT flow
        List<AppointmentSummaryResponse> recentAppointments = appointmentRepository
                .findTopByPatientIdAndTenantIdOrderByAppointmentDateDesc(
                        patientId, tenantId, PageRequest.of(0, 5))
                .stream()
                .map(appt -> AppointmentSummaryResponse.builder()
                        .appointmentId(appt.getId())
                        .appointmentDate(appt.getAppointmentDate() != null
                                ? appt.getAppointmentDate().toString() : null)
                        .doctorName(appt.getDoctor() != null
                                ? appt.getDoctor().getUser().getFullName() : null)
                        .departmentName(appt.getDoctor() != null && appt.getDoctor().getDepartment() != null
                                ? appt.getDoctor().getDepartment().getName() : null)
                        .status(appt.getStatus() != null ? appt.getStatus().name() : null)
                        .build())
                .collect(Collectors.toList());

        log.info("IPD admission context loaded for patient {} (tenant {}): {} doctors, {} wards, {} policies",
                patientId, tenantId, doctors.size(), wards.size(), policies.size());

        return IpdBookingContextResponse.builder()
                .doctors(doctors)
                .wards(wards)
                .insurancePolicies(policies)
                .recentAppointments(recentAppointments)
                .build();
    }

    private DoctorSummary mapDoctor(Doctor doctor) {
        String name = doctor.getUser() != null ? doctor.getUser().getFullName() : "Unknown";
        String specialisation = doctor.getDepartment() != null ? doctor.getDepartment().getName() : null;
        return DoctorSummary.builder()
                .doctorId(doctor.getId())
                .doctorName(name)
                .qualification(doctor.getQualification())
                .specialisation(specialisation)
                .build();
    }
}
