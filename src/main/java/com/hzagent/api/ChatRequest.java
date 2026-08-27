package com.hzagent.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChatRequest(
        @NotBlank(message = " message 不能为空")
        @Size(max = 2000, message = "message 不能超过2000个字符")
        String message
) {
}
