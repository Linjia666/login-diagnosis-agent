package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;

import java.util.List;
import java.util.Map;

// model_switch_history 表的数据访问接口：SQL 在 resources/mapper/ModelSwitchHistoryMapper.xml
@Mapper
public interface ModelSwitchHistoryMapper {

    // 写入一条切换记录：自增主键回填到入参 Map 的 id 键上
    int insertHistory(Map<String, Object> param);

    // 全部切换历史（倒序，关联配置名称）
    List<Map<String, Object>> selectHistory();

    // 最近一条切换记录：只取 id / from_config_id / to_config_id，回滚时定位上一配置
    Map<String, Object> selectLatest();
}
