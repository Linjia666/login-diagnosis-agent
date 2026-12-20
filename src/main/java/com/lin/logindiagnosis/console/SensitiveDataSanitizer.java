package com.lin.logindiagnosis.console;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 4b 敏感数据统一脱敏器（后端出口过滤，不依赖前端遮罩）
// 双通道：字段名通道（密码/token/Authorization/secret 类字段名整段替换）+ 文本正则通道（secret 键值、Bearer、手机号、邮箱、IPv4）
// 角色口径：密码/token/Authorization 类任何角色都替换为 [已脱敏]；手机号/邮箱/IP 仅 OBSERVER 掩码（OPERATOR/ADMIN 原文）
// 命中类型（hit types）任何角色都收集，供 SENSITIVE_VIEW 审计判定使用；无登录态（role=null）按最严格 OBSERVER 口径处理
@Component
public class SensitiveDataSanitizer {

    public static final String REDACTED = "[已脱敏]";

    // SENSITIVE_VIEW 审计 detail.hit_types 使用的命中类型
    public static final String HIT_SECRET_FIELD = "secret_field";
    public static final String HIT_SECRET_TEXT = "secret_text";
    public static final String HIT_PHONE = "phone";
    public static final String HIT_EMAIL = "email";
    public static final String HIT_IP = "ip";

    // 字段名通道：忽略大小写后包含任一关键字即整段替换（含 token_id、access_token、api_key、password 等）
    private static final String[] SECRET_FIELD_KEYWORDS = {
            "password", "passwd", "pwd", "token", "authorization", "secret", "api_key", "apikey", "cookie"
    };

    // Authorization 头：键可带 JSON 引号，值兼容 Bearer/Basic 方案与完整令牌字符集（含 base64 的 + / =）
    // 审查修复：原文只认无引号且 Bearer 前缀，JSON 写法/小写 basic/带 +/= 的令牌会漏脱敏
    private static final Pattern AUTHORIZATION_PATTERN =
            Pattern.compile("(?i)(\"?authorization\"?\\s*[:=：]\\s*\"?)(?:(?:bearer|basic)\\s+)?[A-Za-z0-9._~+/=\\-]+");
    // 裸 Bearer 令牌（字符集与 Authorization 一致，含 base64 的 + / = ~）
    // 审查修复：\b 在 Java 中按 Unicode 词边界判定，中文紧贴 Bearer 时（如“裸Bearer ...”）不成立，改用 ASCII 负向后顾
    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)(?<![A-Za-z])bearer\\s+[A-Za-z0-9._~+/=\\-]+");
    // 文本中的 secret 键值对（英文/中文键名，分隔符 : = ：；兼容 JSON 引号包裹的键与值）
    private static final Pattern SECRET_KV_PATTERN = Pattern.compile(
            "(?i)(\"?(?:password|passwd|pwd|token|access[_-]?token|refresh[_-]?token|token[_-]?id"
                    + "|authorization|api[_-]?key|apikey|secret|cookie|密码|口令|令牌|密钥)\"?\\s*[:=：]\\s*)"
                    + "(\"[^\"]*\"|[^\\s,;，；]+)");
    // 手机号：138****1234（保留前 3 后 4）
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)");
    // 邮箱：a***@x.com（保留首字符与域名）
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("([A-Za-z0-9._%+\\-])[A-Za-z0-9._%+\\-]*@([A-Za-z0-9.\\-]+\\.[A-Za-z]{2,})");
    // IPv4：末段打码 192.168.*.* → 前 3 段保留 + .*
    private static final Pattern IPV4_PATTERN =
            Pattern.compile("(?<!\\d)(\\d{1,3}(?:\\.\\d{1,3}){2})\\.\\d{1,3}(?!\\d)");

    // 单次脱敏上下文：收集命中类型与是否真正发生替换（用于 step.redacted 与 SENSITIVE_VIEW 判定）
    public static final class Context {
        private final ConsoleRole role;
        private final Set<String> hitTypes = new LinkedHashSet<>();
        private boolean replaced;

        private Context(ConsoleRole role) {
            this.role = role;
        }

        public Set<String> hitTypes() {
            return hitTypes;
        }

        public boolean isReplaced() {
            return replaced;
        }

        // 子上下文（按步骤）合并进总上下文
        public void merge(Context other) {
            if (other == null) {
                return;
            }
            hitTypes.addAll(other.hitTypes);
            replaced = replaced || other.isReplaced();
        }
    }

    public Context newContext(ConsoleRole role) {
        return new Context(role);
    }

    // 递归脱敏任意值（Map/List/String；其余类型原样返回），不修改入参对象
    public Object sanitizeWith(Object value, Context ctx) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return sanitizeTextWith(text, ctx);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() == null ? null : String.valueOf(entry.getKey());
                Object raw = entry.getValue();
                if (key != null && isSecretField(key)) {
                    // 字段名通道：非空值整段替换，不再递归；空值（如 token_id=NULL）原样保留，避免无敏感值的任务误触发 SENSITIVE_VIEW
                    if (raw == null || (raw instanceof String s && s.isBlank())) {
                        out.put(key, raw);
                    } else {
                        ctx.hitTypes.add(HIT_SECRET_FIELD);
                        out.put(key, REDACTED);
                        ctx.replaced = true;
                    }
                } else {
                    out.put(key, sanitizeWith(raw, ctx));
                }
            }
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) {
                out.add(sanitizeWith(item, ctx));
            }
            return out;
        }
        return value;
    }

    // 文本正则通道：任何角色替换 secret 类；仅 OBSERVER/无角色替换手机号/邮箱/IP；命中类型始终收集
    public String sanitizeTextWith(String text, Context ctx) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        boolean maskPersonal = ctx.role == null || ctx.role == ConsoleRole.OBSERVER;

        // 1) secret 类（任何角色都不可回显原文）
        String result = replaceSecret(text, ctx);
        result = replaceIfMatched(result, BEARER_PATTERN, "Bearer " + REDACTED, ctx, HIT_SECRET_TEXT, true);
        result = replaceIfMatched(result, SECRET_KV_PATTERN, "$1" + REDACTED, ctx, HIT_SECRET_TEXT, true);

        // 2) 手机号/邮箱/IP：先检测（任何角色都记命中），仅 maskPersonal 时替换
        result = replaceIfMatched(result, PHONE_PATTERN, "$1****$2", ctx, HIT_PHONE, maskPersonal);
        result = replaceIfMatched(result, EMAIL_PATTERN, "$1***@$2", ctx, HIT_EMAIL, maskPersonal);
        result = replaceIfMatched(result, IPV4_PATTERN, "$1.*", ctx, HIT_IP, maskPersonal);
        return result;
    }

    // 便捷入口：纯文本脱敏（不关心命中收集的场景）
    public String sanitizeText(String text, ConsoleRole role) {
        return sanitizeTextWith(text, newContext(role));
    }

    // 判断字段名是否命中 secret 类（整段替换）
    public boolean isSecretField(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String lower = key.toLowerCase();
        for (String keyword : SECRET_FIELD_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private String replaceSecret(String text, Context ctx) {
        String result = replaceIfMatched(text, AUTHORIZATION_PATTERN, "$1" + REDACTED, ctx, HIT_SECRET_TEXT, true);
        return result;
    }

    // 统一的正则替换：命中即记 hitType；doReplace 为 true 才做替换并标 replaced
    private String replaceIfMatched(String text, Pattern pattern, String replacement,
                                    Context ctx, String hitType, boolean doReplace) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        matcher.reset();
        ctx.hitTypes.add(hitType);
        if (!doReplace) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        while (matcher.find()) {
            matcher.appendReplacement(sb, replacement);
        }
        matcher.appendTail(sb);
        String replacedText = sb.toString();
        if (!replacedText.equals(text)) {
            ctx.replaced = true;
        }
        return replacedText;
    }
}
