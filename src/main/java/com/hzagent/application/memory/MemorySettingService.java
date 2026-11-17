package com.hzagent.application.memory;

import com.hzagent.infrastructure.database.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemorySettingService {

    private static final long LOCAL_USER_ID = 1L;
    private final UserRepository userRepository;

    public MemorySettingService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    //读取当前用户的记忆是否抽取的开关
    public boolean isAutoExtractionEnabled() {
        return userRepository.findById(LOCAL_USER_ID).orElseThrow(() -> new IllegalStateException("本地用户不存在")).memoryAutoExtraction();
    }

    //修改开关
    @Transactional
    public boolean setAutoExtraction(boolean enabled) {
        int changed=userRepository.updateMemoryAutoExtraction(LOCAL_USER_ID,enabled);
        if (changed!=1) {
            throw new IllegalStateException("自动抽取设置更新失败");
        }
        return enabled;
    }
}
