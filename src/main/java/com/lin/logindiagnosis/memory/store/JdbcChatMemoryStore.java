package com.lin.logindiagnosis.memory.store;

import com.lin.logindiagnosis.mapper.ChatMemorySnapshotMapper;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

// 数据库版记忆仓库（版本化快照）：实现框架的 ChatMemoryStore 接口
// 每次保存都新增一个版本行，永不覆盖；读取只取最新版本
// 接口方法签名保持原样，只把内部实现换成 ChatMemorySnapshotMapper
@Component
@RequiredArgsConstructor
public class JdbcChatMemoryStore implements ChatMemoryStore {

    // 数据访问经 ChatMemorySnapshotMapper（SQL 在 resources/mapper/ChatMemorySnapshotMapper.xml）
    private final ChatMemorySnapshotMapper chatMemorySnapshotMapper;

    // 取：只取最新版本的那一行——旧版本是给审计留的，不参与对话
    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        List<String> rows = chatMemorySnapshotMapper.selectLatestMessages(memoryId.toString());
        if (rows.isEmpty()) {
            return List.of();
        }
        return ChatMessageDeserializer.messagesFromJson(rows.get(0));
    }

    // 存：先查当前最大版本号，新数据以 version+1 插入成新的一行
// 每个历史状态都留着，带 created_at 时间戳，谁也覆盖不了谁
    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        int maxVersion = chatMemorySnapshotMapper.maxVersion(memoryId.toString());
        String json = ChatMessageSerializer.messagesToJson(messages);
        chatMemorySnapshotMapper.insertSnapshot(memoryId.toString(), maxVersion + 1, json);
    }

    // 删：删掉这个会话的全部版本——真删除本来就该彻底
    @Override
    public void deleteMessages(Object memoryId) {
        chatMemorySnapshotMapper.deleteByMemoryId(memoryId.toString());
    }
}
