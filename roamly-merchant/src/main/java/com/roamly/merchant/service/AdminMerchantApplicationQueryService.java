package com.roamly.merchant.service;

import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.vo.MerchantApplicationReviewDetailVO;
import com.roamly.merchant.vo.MerchantApplicationReviewListItemVO;
import com.roamly.api.identity.AdminAuthority;
import java.time.LocalDateTime;

/** 提供管理端入驻申请的只读审核上下文。 */
public interface AdminMerchantApplicationQueryService {
    /** 按状态、地域、类目、手机号与提交时间分页查询申请。 */
    PageResult<MerchantApplicationReviewListItemVO> list(AdminAuthority authority,
        MerchantApplicationStatus status,String cityCode,Long shopTypeId,String phone,
        LocalDateTime submittedFrom,LocalDateTime submittedTo,int page,int size);
    /** 查询敏感详情，并确保权威依赖和查看审计成功。 */
    MerchantApplicationReviewDetailVO get(AdminAuthority authority,String applicationId);
    /** 读取申请实际绑定的私有媒体内容。 */
    AdminMediaContent readMedia(AdminAuthority authority,String applicationId,String mediaId);

    /** 私有媒体字节和HTTP响应元数据。 */
    record AdminMediaContent(byte[] content,String mimeType,String filename) {
        public AdminMediaContent { content=content.clone(); }
        @Override public byte[] content() { return content.clone(); }
    }
}
