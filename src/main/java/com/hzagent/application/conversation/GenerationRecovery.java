package com.hzagent.application.conversation;


import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.stereotype.Component;


@Component
@ConditionalOnProperty(name = "chat.recover-on-startup", havingValue = "true", matchIfMissing = true)
public class GenerationRecovery {
    private static final Logger log = LoggerFactory.getLogger(GenerationRecovery.class);
    private final ConversationService conversationService;

    public GenerationRecovery(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    //自动执行
    @PostConstruct
    public void recover() {
        int updated = conversationService.interruptUnfinishGenerations();
        log.info("Interrupted unfinished replies on startup:count={}", updated);
    }
}
