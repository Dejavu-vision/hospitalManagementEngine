package com.curamatrix.hsm.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "parameter_options", indexes = {
    @Index(name = "idx_param_opt_tpl_param", columnList = "template_parameter_id, display_order")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ParameterOption {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "template_parameter_id")
    private TemplateParameter templateParameter;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parameter_id")
    private InvestigationParameter parameter;

    @Column(name = "option_value", nullable = false, length = 120)
    private String optionValue;

    @Column(name = "option_label", nullable = false, length = 150)
    private String optionLabel;

    @Column(name = "is_abnormal", nullable = false)
    @Builder.Default
    private boolean abnormal = false;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private Integer displayOrder = 0;

    @Column(name = "default_selected", nullable = false)
    @Builder.Default
    private boolean defaultSelected = false;
}
