package com.curamatrix.hsm.dto.request;

import com.curamatrix.hsm.enums.RoleName;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UpdateUserRequest {
    @Email(message = "Invalid email format")
    private String email;     // optional — only updated if non-null and non-blank
    @Size(max = 150, message = "Full name must not exceed 150 characters")
    private String fullName;
    @Pattern(regexp = "^$|^[0-9]{10,15}$", message = "Phone must be 10 to 15 digits")
    private String phone;
    @Size(min = 6, max = 128, message = "Password must be at least 6 characters")
    private String password;  // optional — only set if non-null

    // Doctor-specific fields (optional — only processed for doctors)
    private String qualification;
    private String licenseNumber;
    @Min(value = 0, message = "Experience cannot be negative")
    private Integer experience;
    @DecimalMin(value = "0.0", message = "Consultation fee cannot be negative")
    private Double consultationFee;  // null = clear override (use catalog rate)
    private Long departmentId;

    // Role change
    private RoleName role;

    // Shift (for receptionist/nurse/lab tech)
    private String shift;

    // Flag to distinguish "field not sent" from "field explicitly set to null"
    private boolean consultationFeeProvided = false;

    public void setConsultationFee(Double consultationFee) {
        this.consultationFee = consultationFee;
        this.consultationFeeProvided = true;
    }
}
