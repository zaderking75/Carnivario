package duocuc.cl.rodrigo.carnivariokafkaadmin.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record TopicRequest(
        @NotBlank @Size(max = 249) @Pattern(regexp = NAME_PATTERN) String name,
        @NotNull @Min(1) @Max(100) Integer partitions,
        @NotNull @Min(1) @Max(10) Short replicas) {
    public static final String NAME_PATTERN = "[a-zA-Z0-9._-]+";
}
