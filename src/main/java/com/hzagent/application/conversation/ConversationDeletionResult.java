package com.hzagent.application.conversation;

/**
 * 删除结果
 */
public enum ConversationDeletionResult {
    DELETED,  //删除成功
    NOT_FOUND,  //没有找到
    GENERATING  //还在生成中，不予删除
}
