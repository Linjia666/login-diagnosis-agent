package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.console.ConsoleRole;
import com.lin.logindiagnosis.console.RequireRole;
import dev.langchain4j.model.chat.ChatModel;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// 临时测试接口：只用来验证大模型能不能通话，验完后面会被正式接口替代
@RestController
@RequiredArgsConstructor
public class ChatTestController {

    // 注入 LlmConfig 里 @Bean 造好的那个 ChatModel — 看，配置类的成果在这里被用上了
    private final ChatModel chatModel;

    // @RequestParam：取地址栏 ?msg= 后面的内容，比如 /api/chat?msg=你好
    @GetMapping("/api/chat")
    @RequireRole(ConsoleRole.OBSERVER)
    public String chat(@RequestParam String msg) {
        // chat() 就是把一句话发给模型、拿回一句话，最核心的调用就长这样
        return chatModel.chat(msg);
    }
}