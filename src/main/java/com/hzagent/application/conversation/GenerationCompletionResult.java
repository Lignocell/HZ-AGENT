package com.hzagent.application.conversation;

/**
 * AI生辰完成后需要的结果类
 */
public enum GenerationCompletionResult {
    COMPLETED,  //成功保存
    ALREADY_COMPLETED,  //相同结果，之前已经保存过
    NOT_FOUND,  //不存在
    STATE_CONFLICT  //当前状态不允许保存
}
