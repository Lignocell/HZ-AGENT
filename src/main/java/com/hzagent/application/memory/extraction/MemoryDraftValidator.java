package com.hzagent.application.memory.extraction;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.hzagent.application.memory.MemoryDraft;
import com.hzagent.application.memory.MemoryRules;

/**
 * 对于草稿的验证，也就是对于用户信息的格式要求
 */
@Component
public class MemoryDraftValidator {

    private static final int MAX_DRAFT = 4;
    private static final int MAX_EVIDENCE_LENGTH = 2000;

    public List<MemoryDraft> validate(MemoryExtractionResult result, String sourceContent) {
        if (sourceContent == null || sourceContent.isBlank()) {
            throw new IllegalArgumentException("原始用户消息不能为空");
        }

        if (result == null || result.drafts() == null) {
            throw new IllegalArgumentException("抽取结果缺少draft");
        }

        if (result.drafts().size() > MAX_DRAFT) {
            throw new IllegalArgumentException("一次最多接受4条记忆候选");
        }
        List<MemoryDraft> validated = new ArrayList<>();
        Set<String> cheekOnlyKeys = new HashSet<>();
        for (MemoryDraft draft : result.drafts()) {
            if (draft == null) {
                throw new IllegalArgumentException("记忆候选不能为空");
            }
            String normalizedContent = MemoryRules.validateAndNormalize(draft.type(), draft.memoryKey(), draft.content());
            if(draft.memoryKey()!=null&& !cheekOnlyKeys.add(draft.memoryKey())) {
                throw new IllegalArgumentException("同一批草稿不能重复包含同一字段");
            }
            String evidence = draft.evidence();
            if (evidence == null || evidence.isBlank()) {
                throw new IllegalArgumentException("候选缺少原文证据");
            }

            if (evidence.length() > MAX_EVIDENCE_LENGTH) {
                throw new IllegalArgumentException("原文证据超过长度限制");
            }

            if (!sourceContent.contains(evidence)) {
                throw new IllegalArgumentException("记忆草稿无法在用户消息中找到");
            }
            if (draft.explicitUpdate() == null) {
                throw new IllegalArgumentException("草稿中缺少explicitUpdate");
            }
            validated.add(new MemoryDraft(draft.type(), draft.memoryKey(), normalizedContent, evidence, draft.explicitUpdate()));
        }
        return List.copyOf(validated);
    }
}
