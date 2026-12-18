package com.lin.logindiagnosis.config;

import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.stdio.StdioMcpTransport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Map;

// MCP 客户端配置：把外部的登录系统 MCP Server 接进来，变成 Agent 能用的工具集
// Server 是独立进程（独立 jar），应用启动后首次用时以 stdio 方式把它拉起来，工具清单和调用都走协议
@Configuration
public class McpConfig {

    // Server 的 jar 路径（可被配置覆盖，以后换部署方式只改这一处）
    @Value("${mcp.server.jar:C:/Users/31351/IdeaProjects/login-diagnosis-agent/mcp-server/target/login-mcp-server-1.0.0.jar}")
    private String serverJar;

    // auth-service 基础地址：MCP Server 通过环境变量 AUTH_BASE_URL 拿到，用于调内部只读接口
    @Value("${auth.base-url:http://localhost:8082}")
    private String authBaseUrl;

    // 内部接口密钥：复用事件侧已有的 events.internal-key，经环境变量 INTERNAL_API_KEY 传给 MCP Server
    @Value("${events.internal-key:dev-internal-key}")
    private String internalApiKey;

    // MCP 客户端：负责和 Server 进程握手、拉工具清单、转发工具调用；应用关闭时随 Spring 一起关
    @Bean(destroyMethod = "close")
    public McpClient mcpClient() {
        StdioMcpTransport transport = new StdioMcpTransport.Builder()
                .command(List.of("java", "-jar", serverJar))
                // 子进程环境变量：auth 地址与内部密钥，由主工程配置统一注入，不在 MCP Server 里写死
                .environment(Map.of(
                        "AUTH_BASE_URL", authBaseUrl,
                        "INTERNAL_API_KEY", internalApiKey))
                .logEvents(true)   // 把协议往来打进日志，排障时能看到每次调用的原文
                .build();
        // 注意：1.1.0-beta7 的 DefaultMcpClient 没有静态 builder()，只能 new 一个 Builder
        return new DefaultMcpClient.Builder()
                .key("login-server")
                .transport(transport)
                .build();
    }

    // 工具提供者：把 Server 的工具包成 LangChain4j 的 ToolProvider，挂到 AiServices 上
    @Bean
    public McpToolProvider mcpToolProvider(McpClient mcpClient) {
        return McpToolProvider.builder()
                .mcpClients(mcpClient)
                // 只放行两个只读工具：就算 Server 以后加了写工具，Agent 也看不见（最小权限）
                .filterToolNames("queryAccount", "queryLoginRecords")
                // Server 挂了就让这次调用失败，绝不让模型在没工具的情况下硬编数据
                .failIfOneServerFails(true)
                .build();
    }
}