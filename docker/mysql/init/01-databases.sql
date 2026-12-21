-- MySQL 首次初始化空数据卷时自动执行（/docker-entrypoint-initdb.d）
-- 两应用的 schema.sql 都只有 CREATE TABLE IF NOT EXISTS、不含建库语句，所以这里必须先建两个库
CREATE DATABASE IF NOT EXISTS login_agent CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS auth_demo  CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
