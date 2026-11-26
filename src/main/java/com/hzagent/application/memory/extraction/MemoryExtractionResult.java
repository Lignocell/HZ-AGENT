package com.hzagent.application.memory.extraction;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import com.hzagent.application.memory.MemoryDraft;

public record MemoryExtractionResult(
        @JsonProperty("candidates")
        List<MemoryDraft> drafts) {
}
