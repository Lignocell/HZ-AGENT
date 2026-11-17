package com.hzagent.api.memory;


import com.hzagent.application.memory.MemorySettingService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/settings/memory")
public class MemorySettingController {

    private final MemorySettingService settingService;


    public MemorySettingController(MemorySettingService settingService) {
        this.settingService = settingService;

    }

    //读取开关
    @GetMapping
    public Map<String, Boolean> get() {
        return Map.of("autoExtraction", settingService.isAutoExtractionEnabled());
    }

    //打开开关
    @PatchMapping
    public Map<String, Boolean> update(@Valid @RequestBody MemorySettingInput input) {
        boolean enabled = settingService.setAutoExtraction(input.autoExtraction());
        return Map.of("autoExtraction", enabled);
    }
}
