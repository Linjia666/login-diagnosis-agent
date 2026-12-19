package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

// model_config 表的数据访问接口：SQL 在 resources/mapper/ModelConfigMapper.xml
// 查询结果统一返回 Map（列名即 key），api_key_cipher 只供服务端解密/复制，绝不直接返回前端
@Mapper
public interface ModelConfigMapper {

    // 全部配置：按 id 升序（newest 在列表末尾），前端自行排序展示
    List<Map<String, Object>> selectAll();

    // 单条配置：含密文，服务端内部使用
    Map<String, Object> selectById(@Param("id") long id);

    // 当前生效配置（active=1，正常只有一条；按 id 倒序兜底取最新）
    Map<String, Object> selectActive();

    // 配置总数：启动种子判断空表用
    int countAll();

    // 新增配置：version=1、active=0 由 SQL 写常量，自增主键回填到入参 Map 的 id 键上
    int insertConfig(Map<String, Object> param);

    // 编辑配置：名称/供应商/地址/模型/密文整体覆盖，version 自增 1（切换不改 version）
    int updateConfig(Map<String, Object> param);

    // 取消全部 active（事务内先清后置，保证同一时刻只有一条 active）
    int clearActive();

    // 把指定配置置为 active
    int setActive(@Param("id") long id);

    // 删除配置：调用方先确认不是 active
    int deleteById(@Param("id") long id);
}
