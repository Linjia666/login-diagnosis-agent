package com.lin.logindiagnosis.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

// 4b 任务人工备注数据访问接口：SQL 全部在 resources/mapper/TaskNoteMapper.xml
@Mapper
public interface TaskNoteMapper {

    // 新增备注：主键回填到入参 Map 的 id
    int insertNote(Map<String, Object> param);

    // 某任务全部备注：按 id 升序（先写的在前）
    List<Map<String, Object>> selectByTaskId(@Param("taskId") long taskId);
}
