package com.lin.logindiagnosis.controller;

import com.lin.logindiagnosis.modelconfig.ModelConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 模型配置接口：列表/新增/编辑/删除/克隆/测试连接/设为当前/切换历史/回滚
// 响应一律不回 api_key_cipher 或明文 key；失败统一 {success:false,message}，状态码按业务语义（400/404/409/503）
@RestController
@RequestMapping("/api/model-configs")
@RequiredArgsConstructor
public class ModelConfigController {

    private final ModelConfigService modelConfigService;

    // 配置列表：key 只回掩码；当前生效带 active=true
    @GetMapping
    public List<Map<String, Object>> list() {
        return modelConfigService.list();
    }

    // 新增配置：key 必填，加密入库；新配置默认非 active
    @PostMapping
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> body) {
        return modelConfigService.create(body);
    }

    // 编辑配置：字段可选，api_key 留空保持原 key，version 递增
    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable long id,
                                      @RequestBody(required = false) Map<String, Object> body) {
        return modelConfigService.update(id, body);
    }

    // 删除配置：当前生效的配置返回 409
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable long id) {
        return modelConfigService.delete(id);
    }

    // 克隆配置：后端原样复制密文，前端不接触明文
    @PostMapping("/{id}/clone")
    public Map<String, Object> cloneConfig(@PathVariable long id,
                                           @RequestBody(required = false) Map<String, Object> body) {
        return modelConfigService.cloneConfig(id, body);
    }

    // 测试连接：发一次最小请求，返回 {success, latency_ms, message}
    @PostMapping("/{id}/test")
    public Map<String, Object> test(@PathVariable long id) {
        return modelConfigService.test(id);
    }

    // 设为当前：先测试连接，失败 409 不切换、不写历史
    @PostMapping("/{id}/activate")
    public Map<String, Object> activate(@PathVariable long id,
                                        @RequestBody(required = false) Map<String, Object> body) {
        return modelConfigService.activate(id, body);
    }

    // 切换历史：倒序，含 from/to 配置名称与操作人/原因/时间
    @GetMapping("/switch-history")
    public List<Map<String, Object>> history() {
        return modelConfigService.history();
    }

    // 回滚到最近一次切换的上一配置（本质是再切换一次，同样写历史）
    @PostMapping("/rollback")
    public Map<String, Object> rollback(@RequestBody(required = false) Map<String, Object> body) {
        return modelConfigService.rollback(body);
    }

    // 业务异常转 JSON：{success:false,message} + 对应状态码
    @ExceptionHandler(ModelConfigService.ModelConfigException.class)
    public ResponseEntity<Map<String, Object>> handleBusiness(ModelConfigService.ModelConfigException e) {
        return error(e.status(), e.getMessage());
    }

    // 主密钥缺失/非法等运行环境问题：503 + 固定文案，不透传原始异常细节
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleState(IllegalStateException e) {
        return error(503, "模型配置服务暂不可用（请检查 MODEL_CONFIG_MASTER_KEY 主密钥配置或服务端日志）");
    }

    private ResponseEntity<Map<String, Object>> error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", message);
        return ResponseEntity.status(status).body(body);
    }
}
