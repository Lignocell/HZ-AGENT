package com.hzagent.api.memory;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateMemoryInput(
        @NotBlank(message = "记忆类型不能为空")
        @Size(max = 16)
        String type,

        @Size(max = 100)
        String memoryKey,

        @Size(max = 300, message = "记忆字段值不能超过300个字符")
        String memoryValue,

        @Size(max = 500, message = "记忆文本不能超过500个字符")
        String content
) {
}