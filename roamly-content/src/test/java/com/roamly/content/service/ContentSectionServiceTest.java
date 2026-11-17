package com.roamly.content.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.content.entity.ContentSection;
import com.roamly.content.entity.SectionFollow;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentSectionMapper;
import com.roamly.content.mapper.SectionFollowMapper;
import com.roamly.content.service.impl.ContentSectionServiceImpl;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.security.ContentConsumerAuthority;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class ContentSectionServiceTest {
    private final ContentSectionMapper sections = mock(ContentSectionMapper.class);
    private final SectionFollowMapper follows = mock(SectionFollowMapper.class);
    private final ContentConsumerAuthority authority = mock(ContentConsumerAuthority.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private ContentSectionServiceImpl service;

    @BeforeEach void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new ContentSectionServiceImpl(
                sections, follows, authority, new TransactionTemplate(transactionManager));
    }

    @Test void anonymousListDoesNotReadFollowRelations() {
        when(authority.optional()).thenReturn(null);
        when(sections.selectList(any())).thenReturn(List.of(section(1L, 1)));
        assertFalse(service.listEnabledSections(false).getFirst().followedByMe());
        verify(follows, never()).selectList(any());
    }

    @Test void followedOnlyRequiresIdentityAndMarksResults() {
        when(authority.require()).thenReturn(new ConsumerSummary("7", "游客", null));
        SectionFollow relation = new SectionFollow(); relation.setSectionId(2L);
        when(follows.selectList(any())).thenReturn(List.of(relation));
        when(sections.selectList(any())).thenReturn(List.of(section(2L, 1)));
        assertTrue(service.listEnabledSections(true).getFirst().followedByMe());
    }

    @Test void disabledSectionUsesStableNotFound() {
        when(sections.selectById(3L)).thenReturn(section(3L, 0));
        BusinessException error = assertThrows(BusinessException.class, () -> service.getEnabledSection(3L));
        assertEquals(404, error.status());
        assertEquals("SECTION_NOT_FOUND", error.code());
    }

    @Test void existingFollowIsIdempotent() {
        when(sections.selectById(1L)).thenReturn(section(1L, 1));
        when(authority.require()).thenReturn(new ConsumerSummary("7", "游客", null));
        when(follows.selectCount(any())).thenReturn(1L);
        service.follow(1L);
        verify(follows, never()).insert(any(SectionFollow.class));
        InOrder order = inOrder(sections, authority, transactionManager);
        order.verify(sections).selectById(1L);
        order.verify(authority).require();
        order.verify(transactionManager).getTransaction(any());
        order.verify(sections).selectById(1L);
    }

    private ContentSection section(long id, int status) {
        ContentSection section = new ContentSection();
        section.setId(id); section.setCode("ROAM_DAILY"); section.setName("漫游日常");
        section.setAllowShopVisit(0); section.setStatus(status); section.setSort(1);
        return section;
    }
}
