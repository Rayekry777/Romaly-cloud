package com.roamly.identity.service;

import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.identity.ConsumerContentProfile;

/** 为持有授权服务身份的调用方提供消费者权威只读能力。 */
public interface InternalConsumerService {
    /** 验证当前消费者会话并读取最新用户记录，注销即时生效。 */
    ConsumerSummary session();
    /** 读取最小消费者摘要，不泄露账号安全字段。 */
    ConsumerSummary summary(Long userId);
    /** 读取内容发布位置判断所需的当前城市，缺失资料使用既有默认城市。 */
    ConsumerContentProfile contentProfile(Long userId);
}
