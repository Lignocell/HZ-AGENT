package com.hzagent.api.memory;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 请求DTO
 */
public record MemoryExtractionDTO(
        @NotBlank(message = "用户原文不能为空")
        @Size(max = 2000, message = "用户原文不能超过2000字符")
        String message
) {
}
