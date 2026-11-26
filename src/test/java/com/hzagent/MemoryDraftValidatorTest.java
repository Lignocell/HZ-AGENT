package com.hzagent;

import com.hzagent.application.memory.MemoryDraft;
import com.hzagent.application.memory.extraction.MemoryDraftValidator;
import com.hzagent.application.memory.extraction.MemoryExtractionResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MemoryDraftValidatorTest {

    private final MemoryDraftValidator validator = new MemoryDraftValidator();
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void parsesCandidatesIntoDraftsAndValidatesANegativePreference() {
        String json = """
                {
                  "candidates": [
                    {
                      "type": "preference",
                      "memoryKey": "preference.beverage",
                      "content": "  不喝咖啡  ",
                      "evidence": "我现在不喝咖啡了",
                      "explicitUpdate": true
                    }
                  ]
                }
                """;

        MemoryExtractionResult result = jsonMapper.readValue(
                json, MemoryExtractionResult.class
        );
        List<MemoryDraft> validated = validator.validate(
                result, "我现在不喝咖啡了，帮我记住。"
        );

        assertEquals(
                List.of(beverageDraft("不喝咖啡", "我现在不喝咖啡了", true)),
                validated
        );
    }

    @Test
    void normalizesContentWithoutRewritingEvidenceOrTheOriginalDraft() {
        String originalContent = "  先举例\r\n再讲原理\r  ";
        String evidence = "我希望先举例\r\n再讲原理";
        MemoryDraft draft = new MemoryDraft(
                "preference", "preference.reply_style", originalContent,
                evidence, false
        );

        List<MemoryDraft> validated = validateOne(
                draft, "请记住：" + evidence + "。"
        );

        assertEquals("先举例\n再讲原理", validated.get(0).content());
        assertEquals(evidence, validated.get(0).evidence());
        assertEquals(originalContent, draft.content());
        assertThrows(
                UnsupportedOperationException.class,
                () -> validated.add(beverageDraft("喝茶", "我喝茶", false))
        );
    }

    @Test
    void acceptsAnEmptyArrayButRejectsAMissingArray() {
        MemoryExtractionResult empty = jsonMapper.readValue(
                "{\"candidates\":[]}", MemoryExtractionResult.class
        );
        assertTrue(validator.validate(empty, "你好").isEmpty());

        MemoryExtractionResult missing = jsonMapper.readValue(
                "{}", MemoryExtractionResult.class
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> validator.validate(missing, "你好")
        );
    }

    @Test
    void rejectsAMissingSourceOrExtractionResult() {
        MemoryExtractionResult result = new MemoryExtractionResult(List.of(
                beverageDraft("不喝咖啡", "我不喝咖啡", false)
        ));

        for (String source : new String[]{null, "", " \t\r\n"}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> validator.validate(result, source)
            );
        }

        assertThrows(
                IllegalArgumentException.class,
                () -> validator.validate(null, "我不喝咖啡")
        );
    }

    @Test
    void acceptsFourDraftsButRejectsFive() {
        String source = "我叫小周，我是学生，回答简洁，我不喝咖啡，我计划完成项目。";
        List<MemoryDraft> drafts = new ArrayList<>(List.of(
                new MemoryDraft(
                        "profile", "profile.name", "小周", "我叫小周", false
                ),
                new MemoryDraft(
                        "profile", "profile.occupation", "学生", "我是学生", false
                ),
                new MemoryDraft(
                        "preference", "preference.reply_style", "简洁", "回答简洁", false
                ),
                beverageDraft("不喝咖啡", "我不喝咖啡", false)
        ));

        assertEquals(
                4,
                validator.validate(new MemoryExtractionResult(drafts), source).size()
        );

        drafts.add(new MemoryDraft(
                "event", null, "计划完成项目", "我计划完成项目", false
        ));
        assertThrows(
                IllegalArgumentException.class,
                () -> validator.validate(new MemoryExtractionResult(drafts), source)
        );
    }

    @Test
    void rejectsANullDraft() {
        MemoryExtractionResult result = new MemoryExtractionResult(
                Collections.singletonList(null)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> validator.validate(result, "我不喝咖啡")
        );
    }

    @Test
    void rejectsUnsupportedTypesAndMismatchedKeys() {
        List<MemoryDraft> invalidDrafts = List.of(
                new MemoryDraft("profile", "preference.beverage", "小周", "我叫小周", false),
                new MemoryDraft("profile", "profile.age", "小周", "我叫小周", false),
                new MemoryDraft("profile", null, "小周", "我叫小周", false),
                new MemoryDraft("event", "profile.name", "小周", "我叫小周", false),
                new MemoryDraft("unknown", null, "小周", "我叫小周", false),
                new MemoryDraft(null, "profile.name", "小周", "我叫小周", false)
        );

        for (MemoryDraft draft : invalidDrafts) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> validateOne(draft, "我叫小周")
            );
        }
    }

    @Test
    void acceptsAnEventWithoutAKey() {
        MemoryDraft draft = new MemoryDraft(
                "event", null, "做过 Go 后端实习", "我做过 Go 后端实习", false
        );

        assertEquals(
                List.of(draft),
                validateOne(draft, "我做过 Go 后端实习。")
        );
    }

    @Test
    void enforcesDifferentContentLimitsForFactsAndEvents() {
        String name = "名".repeat(300);
        String nameSource = "我叫" + name;
        assertEquals(
                name,
                validateOne(new MemoryDraft(
                        "profile", "profile.name", name, nameSource, false
                ), nameSource).get(0).content()
        );

        String longName = "名".repeat(301);
        String longNameSource = "我叫" + longName;
        assertThrows(
                IllegalArgumentException.class,
                () -> validateOne(new MemoryDraft(
                        "profile", "profile.name", longName, longNameSource, false
                ), longNameSource)
        );

        String event = "经".repeat(500);
        assertEquals(
                event,
                validateOne(new MemoryDraft(
                        "event", null, event, event, false
                ), event).get(0).content()
        );

        String longEvent = "经".repeat(501);
        assertThrows(
                IllegalArgumentException.class,
                () -> validateOne(new MemoryDraft(
                        "event", null, longEvent, longEvent, false
                ), longEvent)
        );
    }

    @Test
    void rejectsBlankContent() {
        for (String content : new String[]{null, "", " \t\r\n"}) {
            MemoryDraft draft = beverageDraft(content, "我不喝咖啡", false);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> validateOne(draft, "我不喝咖啡")
            );
        }
    }

    @Test
    void rejectsBlankOversizedOrInventedEvidence() {
        for (String evidence : new String[]{null, "", " \t\r\n", "我喜欢喝茶"}) {
            MemoryDraft draft = beverageDraft("不喝咖啡", evidence, false);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> validateOne(draft, "我不喝咖啡")
            );
        }

        String evidenceAtLimit = "原".repeat(2000);
        assertEquals(
                evidenceAtLimit,
                validateOne(
                        beverageDraft("不喝咖啡", evidenceAtLimit, false),
                        evidenceAtLimit
                ).get(0).evidence()
        );

        String oversizedEvidence = "原".repeat(2001);
        assertThrows(
                IllegalArgumentException.class,
                () -> validateOne(
                        beverageDraft("不喝咖啡", oversizedEvidence, false),
                        oversizedEvidence
                )
        );
    }

    @Test
    void acceptsFalseUpdateIntentButRejectsAMissingIntent() {
        MemoryDraft ordinaryFact = beverageDraft("不喝咖啡", "我不喝咖啡", false);
        assertEquals(
                Boolean.FALSE,
                validateOne(ordinaryFact, "我不喝咖啡").get(0).explicitUpdate()
        );

        MemoryDraft missingIntent = beverageDraft("不喝咖啡", "我不喝咖啡", null);
        assertThrows(
                IllegalArgumentException.class,
                () -> validateOne(missingIntent, "我不喝咖啡")
        );
    }

    @Test
    void rejectsTheWholeBatchWhenOneDraftIsInvalid() {
        MemoryDraft valid = new MemoryDraft(
                "profile", "profile.name", "小周", "我叫小周", false
        );
        MemoryDraft invalid = beverageDraft("喝茶", "我喜欢喝茶", false);

        assertThrows(
                IllegalArgumentException.class,
                () -> validator.validate(
                        new MemoryExtractionResult(List.of(valid, invalid)),
                        "我叫小周，我不喝咖啡。"
                )
        );
    }

    @Test
    void rejectsTwoDifferentValuesForTheSameFixedKey() {
        MemoryExtractionResult result = new MemoryExtractionResult(List.of(
                beverageDraft("喜欢咖啡", "以前喜欢咖啡", false),
                beverageDraft("不喝咖啡", "现在不喝咖啡了", true)
        ));

        assertThrows(
                IllegalArgumentException.class,
                () -> validator.validate(result, "以前喜欢咖啡，现在不喝咖啡了")
        );
    }

    @Test
    void rejectsRepeatedFixedKeysEvenWhenTheirValuesMatch() {
        MemoryDraft draft = beverageDraft("不喝咖啡", "我不喝咖啡", false);

        assertThrows(
                IllegalArgumentException.class,
                () -> validator.validate(
                        new MemoryExtractionResult(List.of(draft, draft)),
                        "我不喝咖啡"
                )
        );
    }

    @Test
    void permitsMultipleEventsWithoutKeys() {
        List<MemoryDraft> drafts = List.of(
                new MemoryDraft(
                        "event", null, "做过Go实习", "我做过Go实习", false
                ),
                new MemoryDraft(
                        "event", null, "计划完成项目", "我计划完成项目", false
                )
        );

        assertEquals(
                drafts,
                validator.validate(
                        new MemoryExtractionResult(drafts),
                        "我做过Go实习，我计划完成项目"
                )
        );
    }

    private MemoryDraft beverageDraft(
            String content,
            String evidence,
            Boolean explicitUpdate
    ) {
        return new MemoryDraft(
                "preference", "preference.beverage", content,
                evidence, explicitUpdate
        );
    }

    private List<MemoryDraft> validateOne(MemoryDraft draft, String source) {
        return validator.validate(
                new MemoryExtractionResult(List.of(draft)), source
        );
    }
}
