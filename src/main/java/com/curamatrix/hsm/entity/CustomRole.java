package com.curamatrix.hsm.entity;

import com.curamatrix.hsm.enums.RoleName;
import jakarta.persistence.*;
import lombok.*;

import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "hospital_custom_roles", uniqueConstraints = {
    @UniqueConstraint(name = "uk_custom_role_code_tenant", columnNames = {"code", "tenant_id"})
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CustomRole extends TenantAwareEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, length = 100)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "base_role", nullable = false, length = 50)
    private RoleName baseRole;

    @Column(length = 300)
    private String description;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "hospital_custom_role_pages", joinColumns = @JoinColumn(name = "custom_role_id"))
    @Column(name = "page_key", length = 100)
    @Builder.Default
    private Set<String> pageKeys = new HashSet<>();

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;
}
