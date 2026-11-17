package com.roamly.support.service;

import com.roamly.support.vo.CustomerServiceAttachmentVO;
import org.springframework.web.multipart.MultipartFile;

/** 消费者、商户与管理员客服附件的临时上传、私有读取和删除能力。 */
public interface SupportAttachmentService {
    /** 为当前申请人拥有的工单上传24小时临时图片。 */
    CustomerServiceAttachmentVO upload(long ticketId, MultipartFile file, Actor actor);

    /** 复核工单和消息可见性后读取私有附件正文。 */
    AttachmentContent read(long ticketId, long attachmentId, Actor actor);

    /** 删除当前申请人本人上传且尚未绑定的临时附件。 */
    void deleteTemporary(long ticketId, long attachmentId, Actor actor);

    enum Actor { CONSUMER, MERCHANT, ADMIN }

    /** 附件下载所需的安全文件名、类型和防御性复制正文。 */
    record AttachmentContent(String filename, String mimeType, byte[] content) {
        public AttachmentContent {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }
}
