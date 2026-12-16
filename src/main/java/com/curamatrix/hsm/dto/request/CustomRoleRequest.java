package com.curamatrix.hsm.dto.request;

import com.curamatrix.hsm.enums.RoleName;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.Set;

@Data
public class CustomRoleRequest {

    @NotBlank(message = "Role name is required")
    @Size(min = 2, max = 100, message = "Role name must be between 2 and 100 characters")
    private String name;

    @NotNull(message = "Base authority role is required")
    private RoleName baseRole;

    @Size(max = 300, message = "Description must not exceed 300 characters")
    private String description;

    private Set<String> pageKeys;

    private Boolean active = true;
}
