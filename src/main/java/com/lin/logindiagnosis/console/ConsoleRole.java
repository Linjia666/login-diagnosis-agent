package com.lin.logindiagnosis.console;

// 控制台角色：权限从小到大 OBSERVER < OPERATOR < ADMIN
public enum ConsoleRole {
    OBSERVER(1),
    OPERATOR(2),
    ADMIN(3);

    private final int rank;

    ConsoleRole(int rank) {
        this.rank = rank;
    }

    // 当前角色是否达到所需最小角色
    public boolean atLeast(ConsoleRole required) {
        return required != null && this.rank >= required.rank;
    }

    // 解析角色文本；非法值返回 null（由调用方按参数错误处理）
    public static ConsoleRole parse(String text) {
        if (text == null) {
            return null;
        }
        String normalized = text.trim().toUpperCase();
        for (ConsoleRole role : values()) {
            if (role.name().equals(normalized)) {
                return role;
            }
        }
        return null;
    }
}
