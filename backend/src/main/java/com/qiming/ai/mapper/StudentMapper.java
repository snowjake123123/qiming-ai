package com.qiming.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.qiming.ai.entity.Student;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface StudentMapper extends BaseMapper<Student> {
}
