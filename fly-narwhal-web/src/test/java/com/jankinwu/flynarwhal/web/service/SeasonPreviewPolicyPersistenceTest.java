package com.jankinwu.flynarwhal.web.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.jankinwu.flynarwhal.web.mapper.SeasonPreviewPolicyMapper;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;

class SeasonPreviewPolicyPersistenceTest {
    @Test
    void choicesPersistAndCanBeChangedBeforeSeasonMetadataExists() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:preview_policy_test;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS SEASON_PREVIEW_POLICY");
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(SeasonPreviewPolicyMapper.class);
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        SqlSessionFactory factory = factoryBean.getObject();
        assertNotNull(factory);
        try (SqlSession session = factory.openSession(true)) {
            SeasonPreviewPolicyService service = new SeasonPreviewPolicyService(
                    session.getMapper(SeasonPreviewPolicyMapper.class), jdbc);
            assertFalse(service.shouldDerive("a"));
            service.saveChoice("a", true);
            assertTrue(service.shouldDerive("a"));
            assertFalse(service.shouldDerive("b"));
            service.saveChoice("a", false);
            assertFalse(service.shouldDerive("a"));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM SEASON_PREVIEW_POLICY", Integer.class));
        }
    }
}
