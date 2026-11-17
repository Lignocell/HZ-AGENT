package com.hzagent.application.memory;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record MemoryExtractionResult(
        @JsonProperty("candidates")
        List<MemoryDraft> drafts) {
}
