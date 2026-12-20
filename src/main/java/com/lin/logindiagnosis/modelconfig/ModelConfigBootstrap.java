package com.lin.logindiagnosis.modelconfig;

import com.lin.logindiagnosis.mapper.ModelConfigMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.Map;

// 模型配置启动引导：主密钥校验（ApiKeyCrypto 构造时即校验）→ 空表种子 → 加载 active 配置到运行时
// 优先级最高：先于登录事件自动扫描等 Runner 执行，保证任何建单/执行前运行时已就绪
// 种子来源：当前环境变量 BIGMODEL_API_KEY 与固定智谱地址/模型（key 加密入库，日志只打 id/名称/模型/版本）
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ModelConfigBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ModelConfigBootstrap.class);

    private final ModelConfigMapper configMapper;
    private final ApiKeyCrypto crypto;
    private final ModelRuntime runtime;
    private final TransactionTemplate transactionTemplate;
    // 只持有 Environment，需要种子时再读取属性，不在单例字段长期驻留明文 key
    private final Environment environment;

    public ModelConfigBootstrap(ModelConfigMapper configMapper,
                                ApiKeyCrypto crypto,
                                ModelRuntime runtime,
                                PlatformTransactionManager transactionManager,
                                Environment environment) {
        this.configMapper = configMapper;
        this.crypto = crypto;
        this.runtime = runtime;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (configMapper.countAll() == 0) {
            seedFromEnv();
        }
        Map<String, Object> activeRow = configMapper.selectActive();
        if (activeRow == null) {
            throw new IllegalStateException("模型配置表非空但没有 active 配置，无法初始化模型运行时；请在模型设置页设为当前或修复数据");
        }
        ModelRuntime.ConfigRow row = ModelRuntime.ConfigRow.from(activeRow);
        ModelRuntime.Bundle bundle = runtime.buildBundle(row);
        runtime.activate(row, bundle);
        log.info("模型配置启动加载完成：configId={} name={} provider={} model={} version={}",
                row.id(), row.name(), row.provider(), row.modelName(), row.version());
    }

    // 首次启动种子：智谱 glm-4-flash，使用环境变量里的有效 key（加密后写入，不打印 key）
    private void seedFromEnv() {
        String rawKey = environment.getProperty("bigmodel.api-key");
        String key = rawKey == null ? "" : rawKey.trim();
        if (key.isEmpty()) {
            throw new IllegalStateException("模型配置表为空且环境变量 BIGMODEL_API_KEY 未配置，无法生成种子模型配置");
        }
        String cipher = crypto.encrypt(key);
        Map<String, Object> param = new HashMap<>();
        param.put("name", "智谱 glm-4-flash");
        param.put("provider", "zhipu");
        param.put("baseUrl", "https://open.bigmodel.cn/api/paas/v4");
        param.put("modelName", "glm-4-flash");
        param.put("apiKeyCipher", cipher);
        param.put("createdBy", ModelConfigService.LEGACY_OPERATOR);
        transactionTemplate.executeWithoutResult(status -> {
            configMapper.insertConfig(param);
            long id = ((Number) param.get("id")).longValue();
            configMapper.setActive(id);
        });
        log.info("模型配置种子已生成：id={} name=智谱 glm-4-flash provider=zhipu model=glm-4-flash version=1 active=true（key 已加密入库）",
                param.get("id"));
    }
}
