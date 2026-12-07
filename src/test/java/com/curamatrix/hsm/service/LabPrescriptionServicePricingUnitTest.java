package com.curamatrix.hsm.service;

import com.curamatrix.hsm.context.TenantContext;
import com.curamatrix.hsm.dto.request.LabPrescriptionItemRequest;
import com.curamatrix.hsm.dto.request.ReceptionistLabRegistrationRequest;
import com.curamatrix.hsm.dto.response.LabPrescriptionResponse;
import com.curamatrix.hsm.entity.*;
import com.curamatrix.hsm.enums.ServiceCategory;
import com.curamatrix.hsm.repository.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LabPrescriptionServicePricingUnitTest {

    @Mock
    private LabPrescriptionRepository labPrescriptionRepository;
    @Mock
    private LabServiceRepository labServiceRepository;
    @Mock
    private LabTestRepository labTestRepository;
    @Mock
    private LabServiceService labServiceService;
    @Mock
    private BillingRepository billingRepository;
    @Mock
    private PatientRepository patientRepository;
    @Mock
    private DoctorRepository doctorRepository;
    @Mock
    private AppointmentRepository appointmentRepository;
    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private LabPrescriptionService labPrescriptionService;

    private Patient patient;

    @BeforeEach
    void setUp() {
        TenantContext.setTenantId(1L);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("recep@hospital.com", "pw")
        );

        User staff = User.builder().email("recep@hospital.com").fullName("Desk Staff").build();
        staff.setId(10L);
        when(userRepository.findByEmail("recep@hospital.com")).thenReturn(Optional.of(staff));

        patient = Patient.builder().firstName("Ravi").lastName("Kumar").build();
        patient.setId(99L);
        when(patientRepository.findByIdAndTenantId(99L, 1L)).thenReturn(Optional.of(patient));

        when(labPrescriptionRepository.save(any(LabPrescription.class)))
                .thenAnswer(inv -> {
                    LabPrescription p = inv.getArgument(0);
                    p.setId(501L);
                    return p;
                });

        when(billingRepository.save(any(Billing.class)))
                .thenAnswer(inv -> {
                    Billing b = inv.getArgument(0);
                    b.setId(801L);
                    return b;
                });
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void customPriceOverridesCatalogPrice() {
        LabService cbc = LabService.builder()
                .serviceName("Complete Blood Count")
                .serviceCode("CBC01")
                .category(ServiceCategory.BLOOD_TEST)
                .defaultPrice(new BigDecimal("350.00"))
                .active(true)
                .build();
        cbc.setId(1L);
        cbc.setTenantId(1L);

        when(labServiceRepository.findByIdAndTenantId(1L, 1L)).thenReturn(Optional.of(cbc));

        LabPrescriptionItemRequest item = new LabPrescriptionItemRequest();
        item.setLabServiceId(1L);
        item.setServiceCode("CBC01");
        item.setCustomPrice(new BigDecimal("475.00"));

        ReceptionistLabRegistrationRequest req = new ReceptionistLabRegistrationRequest();
        req.setPatientId(99L);
        req.setItems(List.of(item));

        LabPrescriptionResponse resp = labPrescriptionService.createReceptionistRegistration(req);

        assertEquals(new BigDecimal("475.00"), resp.getTotalAmount());
        assertEquals(new BigDecimal("475.00"), resp.getLabTests().get(0).getBilledPrice());
    }

    @Test
    void mismatchedIdFallsBackToServiceCodeInsteadOfWrongService() {
        LabService wrongIdService = LabService.builder()
                .serviceName("CBC")
                .serviceCode("CBC01")
                .category(ServiceCategory.BLOOD_TEST)
                .defaultPrice(new BigDecimal("350.00"))
                .active(true)
                .build();
        wrongIdService.setId(32L);

        LabService ctBrain = LabService.builder()
                .serviceName("CT Brain (Plain)")
                .serviceCode("CT01")
                .category(ServiceCategory.RADIOLOGY)
                .defaultPrice(new BigDecimal("2200.00"))
                .active(true)
                .build();
        ctBrain.setId(90L);

        when(labServiceRepository.findByIdAndTenantId(32L, 1L)).thenReturn(Optional.of(wrongIdService));
        when(labServiceRepository.findByServiceCodeAndTenantId("CT01", 1L)).thenReturn(Optional.of(ctBrain));
        when(labServiceService.resolvePrice(90L, 1L)).thenReturn(new BigDecimal("2200.00"));

        LabPrescriptionItemRequest item = new LabPrescriptionItemRequest();
        item.setLabServiceId(32L);
        item.setServiceCode("CT01");

        ReceptionistLabRegistrationRequest req = new ReceptionistLabRegistrationRequest();
        req.setPatientId(99L);
        req.setItems(List.of(item));

        LabPrescriptionResponse resp = labPrescriptionService.createReceptionistRegistration(req);

        assertEquals(new BigDecimal("2200.00"), resp.getTotalAmount());
        assertEquals("CT Brain (Plain)", resp.getLabTests().get(0).getLabServiceName());
    }

    @Test
    void catalogOrNewServiceCreatedDeterministicallyWithExactPrice() {
        when(labServiceRepository.findByServiceCodeAndTenantId("DDIM01", 1L)).thenReturn(Optional.empty());
        when(labServiceRepository.save(any(LabService.class))).thenAnswer(inv -> {
            LabService ls = inv.getArgument(0);
            ls.setId(120L);
            return ls;
        });

        LabPrescriptionItemRequest item = new LabPrescriptionItemRequest();
        item.setLabServiceId(null);
        item.setServiceCode("DDIM01");
        item.setServiceName("D-Dimer (Quantitative)");
        item.setCategory("HEMATOLOGY");
        item.setCustomPrice(new BigDecimal("950.00"));

        ReceptionistLabRegistrationRequest req = new ReceptionistLabRegistrationRequest();
        req.setPatientId(99L);
        req.setItems(List.of(item));

        LabPrescriptionResponse resp = labPrescriptionService.createReceptionistRegistration(req);

        assertEquals(new BigDecimal("950.00"), resp.getTotalAmount());
        assertEquals("D-Dimer (Quantitative)", resp.getLabTests().get(0).getLabServiceName());
        assertEquals(new BigDecimal("950.00"), resp.getLabTests().get(0).getBilledPrice());
    }
}
