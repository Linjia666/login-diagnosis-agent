package com.lin.logindiagnosis.modelconfig;

import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

// API Key 加解密：AES-GCM，主密钥只从环境变量 MODEL_CONFIG_MASTER_KEY 读取（Base64 编码的 32 字节）
// 密文格式：v1:Base64(IV(12B) || 密文与 16B tag)。主密钥不进数据库、不进 git、不进日志；缺失/非法直接拒绝启动
// 本类不依赖 Spring 配置属性，避免主密钥被写进 application.yml 或配置文件
@Component
public class ApiKeyCrypto {

    private static final String ENV_NAME = "MODEL_CONFIG_MASTER_KEY";
    private static final String PREFIX = "v1:";
    private static final int IV_LENGTH = 12;
    private static final int KEY_LENGTH_BYTES = 32;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public ApiKeyCrypto() {
        String raw = System.getenv(ENV_NAME);
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("未配置环境变量 " + ENV_NAME
                    + "（需 Base64 编码的 32 字节主密钥），拒绝启动与保存模型配置");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("环境变量 " + ENV_NAME
                    + " 格式非法：需 Base64 编码的 32 字节主密钥", e);
        }
        if (decoded.length != KEY_LENGTH_BYTES) {
            throw new IllegalStateException("环境变量 " + ENV_NAME
                    + " 长度非法：解码后应为 32 字节，实际 " + decoded.length + " 字节");
        }
        this.key = new SecretKeySpec(decoded, "AES");
    }

    // 加密：每次生成新的随机 12 字节 IV，同一明文两次加密密文不同
    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) {
            throw new IllegalArgumentException("API Key 不能为空");
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("API Key 加密失败", e);
        }
    }

    // 解密：密文格式不对或校验失败统一报错，异常文案不携带密文/明文
    public String decrypt(String cipherText) {
        if (cipherText == null || !cipherText.startsWith(PREFIX)) {
            throw new IllegalStateException("API Key 密文格式非法");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(cipherText.substring(PREFIX.length()));
            if (combined.length <= IV_LENGTH) {
                throw new IllegalStateException("API Key 密文长度非法");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            byte[] encrypted = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, IV_LENGTH, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(encrypted);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("API Key 解密失败（主密钥变更或密文损坏）");
        }
    }

    // 列表掩码：解密后只露前 4 后 4；解密失败返回 ****（绝不回退成密文或明文）
    public String maskOfCipher(String cipherText) {
        try {
            return maskPlain(decrypt(cipherText));
        } catch (RuntimeException e) {
            return "****";
        }
    }

    // 掩码规则：过短（<16 字符）整段隐藏，避免前4后4拼起来暴露大部分字符；常规长度前 4 + **** + 后 4
    public static String maskPlain(String plain) {
        if (plain == null || plain.isEmpty()) {
            return "****";
        }
        if (plain.length() < 16) {
            return "****";
        }
        return plain.substring(0, 4) + "****" + plain.substring(plain.length() - 4);
    }
}
