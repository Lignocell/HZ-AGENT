package com.hzagent.api.conversation;

import com.hzagent.application.conversation.ConversationDeletionResult;
import com.hzagent.application.conversation.ConversationService;
import com.hzagent.domain.conversation.Conversation;
import com.hzagent.domain.conversation.ConversationMessage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.ZoneOffset;
import java.util.List;

@RestController
@RequestMapping("/api/conversations")
public class ConversationController {

    private final ConversationService conversationService;

    public ConversationController(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationView create(@Valid @RequestBody CreateConversationInput request) {
        Conversation conversation = conversationService.createConversation(request.title().strip());
        return new ConversationView(
                conversation.id(),
                conversation.title(),
                conversation.createdAt().toInstant(ZoneOffset.UTC),
                conversation.updatedAt().toInstant(ZoneOffset.UTC)
        );
    }

    @GetMapping
    public List<ConversationView> list(
            @RequestParam(name = "page", defaultValue = "0")
            @Min(value = 0, message = "page不能小于0")
            int page,

            @RequestParam(name = "size", defaultValue = "20")
            @Min(value = 1, message = "size不能小于1")
            @Max(value = 100, message = "size不能大于100")
            int size
    ) {
        return conversationService.listConversations(page, size).stream()
                .map(conversation -> new ConversationView(
                        conversation.id(),
                        conversation.title(),
                        conversation.createdAt().toInstant(ZoneOffset.UTC),
                        conversation.updatedAt().toInstant(ZoneOffset.UTC)
                )).toList();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable
            @Min(value = 1, message = "会话编号必须大于0")
            Long id
    ) {
        ConversationDeletionResult result = conversationService.deleteConversation(id);
        if (result == ConversationDeletionResult.NOT_FOUND) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        }
        if (result == ConversationDeletionResult.GENERATING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会话正在生成回复，请先暂停生成");
        }
    }

    @GetMapping("/{id}/messages")
    public List<ConversationMessageView> Messages(
            @PathVariable("id")
            @Min(value = 1, message = "会话编号必须大于0")
            Long id,

            @RequestParam(name = "beforeSequence", required = false)
            @Min(value = 1, message = "beforeSequence必须大于0")
            Long beforeSequence,

            @RequestParam(name = "limit", defaultValue = "20")
            @Min(value = 1, message = "limit不能小于1")
            @Max(value = 100, message = "limit不能超过100")
            int limit
    ) {
        List<ConversationMessage> messages = conversationService.listMessages(id, beforeSequence, limit)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在"));

        return messages.stream().map(message -> new ConversationMessageView(
                message.id(),
                message.conversationId(),
                message.sequence(),
                message.role(),
                message.content(),
                message.status(),
                message.model(),
                message.errorCode(),
                message.createdAt().toInstant(ZoneOffset.UTC),
                message.completedAt() == null ? null : message.completedAt().toInstant(ZoneOffset.UTC)
        )).toList();
    }
}
