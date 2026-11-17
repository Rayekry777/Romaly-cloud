package com.roamly.content.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** Content-owned community post persistence model. */
@Data
@TableName("post")
public class ContentPost {
    @TableId(value = "id", type = IdType.INPUT)
    private Long id;
    private Long userId;
    private Long sectionId;
    private Integer shopVisit;
    private Long shopId;
    private String cityCode;
    private String districtCode;
    private String locationGeohash;
    private String locationLabel;
    private String title;
    private String content;
    private Integer likedCount;
    private Integer commentCount;
    private Integer status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
