package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);
    Optional<User> findByEmailIgnoreCase(String email);
    boolean existsByEmail(String email);
    boolean existsByEmailIgnoreCase(String email);
    boolean existsByEmployeeIdAndTenantId(String employeeId, Long tenantId);
    java.util.List<User> findAllByTenantId(Long tenantId);
    long countByTenantId(Long tenantId);

    @org.springframework.data.jpa.repository.Query(
            "SELECT u.tenantId, COUNT(u) FROM User u WHERE u.tenantId IN :tenantIds GROUP BY u.tenantId")
    java.util.List<Object[]> countUsersByTenantIds(
            @org.springframework.data.repository.query.Param("tenantIds") java.util.Collection<Long> tenantIds);
}
