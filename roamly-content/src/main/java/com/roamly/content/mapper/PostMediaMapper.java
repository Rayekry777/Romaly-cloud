package com.roamly.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.content.entity.PostMedia;
import org.apache.ibatis.annotations.Mapper;

/** Reads content-owned post-to-media ordering facts. */
@Mapper
public interface PostMediaMapper extends BaseMapper<PostMedia> {}
