package com.roamly.content.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** Content-owned ordered relation between a post and a platform media asset. */
@Data
@TableName("post_media")
public class PostMedia {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long postId;
    private Long mediaAssetId;
    private Integer sort;
    private LocalDateTime createTime;
}
