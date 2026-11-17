package com.roamly.content.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.content.entity.ContentSection;
import com.roamly.content.entity.SectionFollow;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentSectionMapper;
import com.roamly.content.mapper.SectionFollowMapper;
import com.roamly.content.service.ContentSectionService;
import com.roamly.content.vo.SectionDetailVO;
import com.roamly.content.vo.SectionVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.security.ContentConsumerAuthority;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Uses only content-owned section and follow tables while identity remains the session authority. */
@Service
public class ContentSectionServiceImpl implements ContentSectionService {
    private final ContentSectionMapper sectionMapper;
    private final SectionFollowMapper followMapper;
    private final ContentConsumerAuthority authority;
    private final TransactionTemplate transactions;

    public ContentSectionServiceImpl(ContentSectionMapper sectionMapper, SectionFollowMapper followMapper,
            ContentConsumerAuthority authority, TransactionTemplate transactions) {
        this.sectionMapper = sectionMapper;
        this.followMapper = followMapper;
        this.authority = authority;
        this.transactions = transactions;
    }

    /** Preserves sort then ID ordering and validates a supplied token even for public reads. */
    @Override
    public List<SectionVO> listEnabledSections(boolean followedOnly) {
        ConsumerSummary consumer = followedOnly ? authority.require() : authority.optional();
        Long userId = consumer == null ? null : Long.valueOf(consumer.id());
        Set<Long> followed = followedSectionIds(userId);
        if (followedOnly && followed.isEmpty()) return Collections.emptyList();
        return sectionMapper.selectList(new QueryWrapper<ContentSection>()
                        .eq("status", 1)
                        .in(followedOnly, "id", followed)
                        .orderByAsc("sort", "id"))
                .stream().map(section -> summary(section, followed.contains(section.getId()))).toList();
    }

    /** Hides disabled sections with the same stable 404 result as a missing section. */
    @Override
    public SectionDetailVO getEnabledSection(Long sectionId) {
        ContentSection section = requireEnabled(sectionId);
        ConsumerSummary consumer = authority.optional();
        boolean followed = consumer != null && hasFollow(Long.valueOf(consumer.id()), sectionId);
        return detail(section, followed);
    }

    /** Relies on the unique user/section key to converge concurrent follow requests. */
    @Override
    public void follow(Long sectionId) {
        requireEnabled(sectionId);
        Long userId = Long.valueOf(authority.require().id());
        transactions.executeWithoutResult(status -> {
            requireEnabled(sectionId);
            if (hasFollow(userId, sectionId)) return;
            SectionFollow relation = new SectionFollow();
            relation.setUserId(userId);
            relation.setSectionId(sectionId);
            try { followMapper.insert(relation); }
            catch (DuplicateKeyException ignored) { /* Concurrent follows share the same final state. */ }
        });
    }

    /** Missing follow relations remain a successful no-op. */
    @Override
    public void unfollow(Long sectionId) {
        requireEnabled(sectionId);
        Long userId = Long.valueOf(authority.require().id());
        transactions.executeWithoutResult(status -> {
            requireEnabled(sectionId);
            followMapper.delete(new QueryWrapper<SectionFollow>()
                    .eq("user_id", userId).eq("section_id", sectionId));
        });
    }

    private ContentSection requireEnabled(Long sectionId) {
        ContentSection section = sectionMapper.selectById(sectionId);
        if (section == null || !Integer.valueOf(1).equals(section.getStatus())) {
            throw BusinessException.notFound("SECTION_NOT_FOUND", "分区不存在或已停用");
        }
        return section;
    }

    private Set<Long> followedSectionIds(Long userId) {
        if (userId == null) return Set.of();
        return followMapper.selectList(new QueryWrapper<SectionFollow>()
                        .select("section_id").eq("user_id", userId))
                .stream().map(SectionFollow::getSectionId).collect(Collectors.toUnmodifiableSet());
    }

    private boolean hasFollow(Long userId, Long sectionId) {
        return followMapper.selectCount(new QueryWrapper<SectionFollow>()
                .eq("user_id", userId).eq("section_id", sectionId)) > 0;
    }

    private SectionVO summary(ContentSection section, boolean followed) {
        return new SectionVO(section.getId().toString(), section.getCode(), section.getName(), section.getIcon(),
                Integer.valueOf(1).equals(section.getAllowShopVisit()), followed);
    }

    private SectionDetailVO detail(ContentSection section, boolean followed) {
        return new SectionDetailVO(section.getId().toString(), section.getCode(), section.getName(), section.getIcon(),
                Integer.valueOf(1).equals(section.getAllowShopVisit()), followed,
                section.getDescription(), section.getCover());
    }
}
