package com.roamly.content.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** Content-owned root comment or reply persistence model. */
@Data
@TableName("post_comment")
public class PostComment {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long postId;
    private Long userId;
    private Long rootId;
    private Long parentId;
    private Long replyToUserId;
    private String content;
    private Integer likedCount;
    private Integer replyCount;
    private Integer authorReplied;
    private Integer status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
