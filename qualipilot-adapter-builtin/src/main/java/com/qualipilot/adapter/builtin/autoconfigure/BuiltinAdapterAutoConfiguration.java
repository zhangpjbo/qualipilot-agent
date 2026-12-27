package com.qualipilot.adapter.builtin.autoconfigure;

import com.qualipilot.adapter.builtin.jdbc.SafeJdbcSandboxExecutor;
import com.qualipilot.adapter.builtin.joblog.LocalJobLogProvider;
import com.qualipilot.adapter.builtin.lineage.SqlParserLineageProvider;
import com.qualipilot.adapter.builtin.metadata.StandardJdbcMetadataProvider;
import com.qualipilot.guardrail.pii.PiiMaskingService;
import com.qualipilot.spi.provider.JobLogProvider;
import com.qualipilot.spi.provider.LineageProvider;
import com.qualipilot.spi.provider.MetadataProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * QualiPilot 内置 SPI 适配器自动装配
 * <p>通过 Spring Boot AutoConfiguration 在所有用户自定义 SPI Bean 注册后再兜底装配默认实现，
 * 避免将 @ConditionalOnMissingBean 直接标注在 @Component 类上导致的自匹配跳过问题。</p>
 */
@AutoConfiguration
public class BuiltinAdapterAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(MetadataProvider.class)
    public MetadataProvider standardJdbcMetadataProvider(
            SafeJdbcSandboxExecutor sandboxExecutor,
            PiiMaskingService piiMaskingService) {
        return new StandardJdbcMetadataProvider(sandboxExecutor, piiMaskingService);
    }

    @Bean
    @ConditionalOnMissingBean(LineageProvider.class)
    public LineageProvider sqlParserLineageProvider(JdbcTemplate jdbcTemplate) {
        return new SqlParserLineageProvider(jdbcTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(JobLogProvider.class)
    public JobLogProvider localJobLogProvider(JdbcTemplate jdbcTemplate) {
        return new LocalJobLogProvider(jdbcTemplate);
    }
}
