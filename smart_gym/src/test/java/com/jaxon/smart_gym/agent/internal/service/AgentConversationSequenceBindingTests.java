package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import org.apache.ibatis.reflection.ParamNameResolver;
import org.apache.ibatis.scripting.defaults.DefaultParameterHandler;
import org.junit.jupiter.api.Test;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.jaxon.smart_gym.agent.internal.mapper.AgentConversationMapper;

/** 验证真实 Mapper 参数绑定，不依赖数据库或 Mockito 进程附加。 */
class AgentConversationSequenceBindingTests {
    @Test
    void sequenceUpdateBindsNextSequenceToSqlParameter() throws Exception {
        var configuration = new MybatisConfiguration();
        configuration.addMapper(AgentConversationMapper.class);
        var method = AgentConversationMapper.class.getMethod("advanceMessageSequence",
                Long.class, String.class, int.class, int.class, LocalDateTime.class);
        Object parameters = new ParamNameResolver(configuration, method).getNamedParams(
                new Object[] {95001L, "conv-test", 4, 5, LocalDateTime.of(2026, 11, 18, 10, 0)});
        var statement = configuration.getMappedStatement(AgentConversationMapper.class.getName() + ".advanceMessageSequence");
        var boundSql = statement.getBoundSql(parameters);
        Map<Integer, Object> boundValues = new HashMap<>();
        var prepared = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {PreparedStatement.class}, (proxy, called, args) -> {
                    if (called.getName().startsWith("set")) {
                        boundValues.put((Integer) args[0], args[1]);
                        return null;
                    }
                    throw new UnsupportedOperationException(called.getName());
                });
        assertDoesNotThrow(() -> new DefaultParameterHandler(statement, parameters, boundSql).setParameters(prepared));
        assertEquals(5, boundValues.get(1), "SET last_message_sequence 必须绑定 nextSequence");
        assertEquals(4, boundValues.get(6), "WHERE last_message_sequence 必须绑定 previousSequence");
    }
}
