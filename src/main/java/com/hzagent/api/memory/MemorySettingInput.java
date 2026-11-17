package com.hzagent.api.memory;

import jakarta.validation.constraints.NotNull;

public record MemorySettingInput(
        @NotNull(message = "autoExtraction不能为空")
        Boolean autoExtraction
) {
}
