package com.roamly.content.service;

import com.roamly.content.vo.SectionDetailVO;
import com.roamly.content.vo.SectionVO;
import java.util.List;

/** Provides the official section catalog and consumer follow commands. */
public interface ContentSectionService {
    /** Lists enabled sections, optionally restricted to the current consumer's follows. */
    List<SectionVO> listEnabledSections(boolean followedOnly);
    /** Reads one enabled section with the current consumer's follow state. */
    SectionDetailVO getEnabledSection(Long sectionId);
    /** Idempotently follows an enabled section. */
    void follow(Long sectionId);
    /** Idempotently removes the current consumer's follow relation. */
    void unfollow(Long sectionId);
}
