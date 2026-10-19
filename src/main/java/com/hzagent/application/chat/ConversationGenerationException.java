package com.hzagent.application.chat;

import com.hzagent.application.model.ModelInvocationException;

public class ConversationGenerationException extends ModelInvocationException {

    private final String code;
    private final Boolean saved;  //是否保存成功

    public ConversationGenerationException(String code, String message, Boolean saved, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.saved = saved;
    }

    public String code() {
        return code;
    }

    public Boolean saved() {
        return saved;
    }

}
