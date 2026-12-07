package com.lin.logindiagnosis.observe;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

// 追踪管道配置：把应用产生的 span 按 OTLP 协议发给 Langfuse
// key 缺失就整体关掉观测（返回 noop 实现），应用照常启动——观测是配角，绝不能拖垮主流程
@Configuration
public class TracingConfig {

    // 三个值都从环境变量读，代码里不落任何密钥；HOST 给了默认值，另两个没配就是空串
    @Value("${LANGFUSE_PUBLIC_KEY:}")
    private String publicKey;

    @Value("${LANGFUSE_SECRET_KEY:}")
    private String secretKey;

    @Value("${LANGFUSE_HOST:https://cloud.langfuse.com}")
    private String host;

    @Bean
    public OpenTelemetry openTelemetry() {
        if (publicKey.isBlank() || secretKey.isBlank()) {
            System.out.println("Langfuse 观测未启用：缺少 LANGFUSE_PUBLIC_KEY / LANGFUSE_SECRET_KEY");
            return OpenTelemetry.noop();
        }
        // Langfuse 的 OTLP 接入点固定拼在域名后面；认证是 HTTP Basic：把"公钥:私钥"做 Base64
        String endpoint = host + "/api/public/otel/v1/traces";
        String basicAuth = Base64.getEncoder().encodeToString(
                (publicKey + ":" + secretKey).getBytes(StandardCharsets.UTF_8));
        OtlpHttpSpanExporter exporter = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .addHeader("Authorization", "Basic " + basicAuth)
                .build();
        // 资源属性：告诉接收方这批 span 是哪个服务发的
        Resource resource = Resource.getDefault().merge(Resource.create(
                Attributes.of(AttributeKey.stringKey("service.name"), "login-diagnosis-agent")));
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
                .setResource(resource)
                // 批量导出：span 先攒着成批发送，不让业务线程逐条等网络
                .addSpanProcessor(BatchSpanProcessor.builder(exporter).build())
                .build();
        System.out.println("Langfuse 观测已启用，上报地址：" + endpoint);
        // 只构建、不注册全局：全局注册全局只能做一次，已有组件抢先占了就会冲突；
        // span 全走 Spring 注入的 Tracer，不依赖全局实例，没必要抢这个名额
        return OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .build();
    }

    // 全应用共用一个 Tracer，下一步的监听器靠它创建 span
    @Bean
    public Tracer tracer(OpenTelemetry openTelemetry) {
        return openTelemetry.getTracer("login-diagnosis-agent");
    }
}