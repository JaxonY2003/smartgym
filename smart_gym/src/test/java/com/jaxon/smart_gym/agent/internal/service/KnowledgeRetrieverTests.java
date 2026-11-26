package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

class KnowledgeRetrieverTests {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final KnowledgeRetriever retriever = new KnowledgeRetriever(jdbc);

    @Test
    void questionWithoutSearchableTermsDoesNotReachDatabase() {
        assertTrue(retriever.findForQuestion("怎么？ +123 - *").isEmpty());
        verifyNoInteractions(jdbc);
    }

    @Test
    @SuppressWarnings("unchecked")
    void timeoutFallsBackToOrdinaryAnswer() {
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenThrow(new QueryTimeoutException("synthetic retrieval timeout"));
        assertTrue(retriever.findForQuestion("什么是渐进超负荷？").isEmpty());
    }
}
