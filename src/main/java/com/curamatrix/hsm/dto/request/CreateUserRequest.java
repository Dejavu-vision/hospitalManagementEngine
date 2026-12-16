package com.curamatrix.hsm.dto.request;

import com.curamatrix.hsm.enums.RoleName;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.Set;

@Data
public class CreateUserRequest {
    @NotBlank(message = "Email is required")
    @Email(message = "Invalid email format")
    private String email;

    @NotBlank(message = "Password is required")
    @Size(min = 6, max = 128, message = "Password must be between 6 and 128 characters")
    private String password;

    @NotBlank(message = "Full name is required")
    @Size(min = 2, max = 150, message = "Full name must be between 2 and 150 characters")
    private String fullName;

    @Pattern(regexp = "^$|^[0-9]{10,15}$", message = "Phone must be 10 to 15 digits")
    private String phone;

    @NotNull(message = "Role is required")
    private RoleName role;

    // Optional hospital custom role ID (inherits baseRole + custom role pageKeys)
    private Long customRoleId;

    // Doctor-specific fields (required if role is ROLE_DOCTOR)
    private Long departmentId;
    private String licenseNumber;
    private String qualification;
    @Min(value = 0, message = "Experience years cannot be negative")
    private Integer experienceYears;
    @DecimalMin(value = "0.0", message = "Consultation fee cannot be negative")
    private Double consultationFee;

    // Receptionist-specific fields (required if role is ROLE_RECEPTIONIST)
    // Note: employeeId is auto-generated — not accepted from the client
    private String shift;

    // Extra page access (optional — pages beyond what the role provides)
    private Set<String> allowedPageKeys;
}
