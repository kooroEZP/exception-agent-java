package com.troubleshoot.agent.repository;

import com.troubleshoot.agent.model.AnalysisHistory;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 分析历史记录仓储层
 *
 * <p>基于 Spring JdbcTemplate 实现，启动时自动建表。
 * 提供保存、查询（按ID/会话/服务/分页）等基础CRUD操作。</p>
 */
@Repository
public class AnalysisHistoryRepository {

    private static final Logger log = LoggerFactory.getLogger(AnalysisHistoryRepository.class);

    private final JdbcTemplate jdbcTemplate;

    public AnalysisHistoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 启动时自动建表（CREATE TABLE IF NOT EXISTS）
     */
    @PostConstruct
    public void initTable() {
        String sql = """
            CREATE TABLE IF NOT EXISTS analysis_history (
                id              BIGINT AUTO_INCREMENT PRIMARY KEY,
                session_id      VARCHAR(255)  NOT NULL COMMENT '会话ID',
                service_name    VARCHAR(128)  NULL     COMMENT '服务名称',
                source_type     VARCHAR(32)   NOT NULL DEFAULT 'MANUAL' COMMENT '来源类型: MANUAL/AUTO_LOG/WEBHOOK',
                stack_trace     TEXT          NULL     COMMENT '原始异常堆栈',
                exception_type  VARCHAR(255)  NULL     COMMENT '异常类型',
                diagnosis       TEXT          NULL     COMMENT 'AI诊断结论',
                token_prompt    INT           NOT NULL DEFAULT 0 COMMENT 'Prompt Token数',
                token_completion INT          NOT NULL DEFAULT 0 COMMENT 'Completion Token数',
                token_total     INT           NOT NULL DEFAULT 0 COMMENT '总Token数',
                latency_ms      BIGINT        NOT NULL DEFAULT 0 COMMENT '请求耗时(ms)',
                raw_response    TEXT          NULL     COMMENT 'AI原始响应',
                created_at      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
                updated_at      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
                INDEX idx_session_id (session_id),
                INDEX idx_service_name (service_name),
                INDEX idx_created_at (created_at)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常分析历史记录表'
        """;
        try {
            jdbcTemplate.execute(sql);
            log.info("analysis_history 表初始化完成（CREATE TABLE IF NOT EXISTS）");
        } catch (Exception e) {
            log.error("analysis_history 建表失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 保存分析历史记录
     *
     * @param history 历史记录（无需设置 id/createdAt/updatedAt）
     * @return 自增主键 ID
     */
    public Long save(AnalysisHistory history) {
        String sql = """
            INSERT INTO analysis_history
                (session_id, service_name, source_type, stack_trace, exception_type,
                 diagnosis, token_prompt, token_completion, token_total, latency_ms,
                 raw_response, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;
        LocalDateTime now = LocalDateTime.now();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, history.getSessionId());
            ps.setString(2, history.getServiceName());
            ps.setString(3, history.getSourceType());
            ps.setString(4, history.getStackTrace());
            ps.setString(5, history.getExceptionType());
            ps.setString(6, history.getDiagnosis());
            ps.setInt(7, history.getTokenPrompt());
            ps.setInt(8, history.getTokenCompletion());
            ps.setInt(9, history.getTokenTotal());
            ps.setLong(10, history.getLatencyMs());
            ps.setString(11, history.getRawResponse());
            ps.setTimestamp(12, Timestamp.valueOf(now));
            ps.setTimestamp(13, Timestamp.valueOf(now));
            return ps;
        }, keyHolder);

        Long id = keyHolder.getKey() != null ? keyHolder.getKey().longValue() : null;
        log.debug("历史记录保存成功，id={}", id);
        return id;
    }

    /**
     * 按主键ID查询
     */
    public Optional<AnalysisHistory> findById(Long id) {
        String sql = "SELECT * FROM analysis_history WHERE id = ?";
        List<AnalysisHistory> list = jdbcTemplate.query(sql, ROW_MAPPER, id);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    /**
     * 按会话ID查询（按创建时间倒序）
     */
    public List<AnalysisHistory> findBySessionId(String sessionId) {
        String sql = "SELECT * FROM analysis_history WHERE session_id = ? ORDER BY created_at DESC";
        return jdbcTemplate.query(sql, ROW_MAPPER, sessionId);
    }

    /**
     * 分页查询最近记录（按创建时间倒序）
     *
     * @param page 页码（从1开始）
     * @param size 每页条数
     */
    public List<AnalysisHistory> listRecent(int page, int size) {
        String sql = "SELECT * FROM analysis_history ORDER BY created_at DESC LIMIT ? OFFSET ?";
        int offset = (page - 1) * size;
        return jdbcTemplate.query(sql, ROW_MAPPER, size, offset);
    }

    /**
     * 按服务名称分页查询（按创建时间倒序）
     */
    public List<AnalysisHistory> listByService(String serviceName, int page, int size) {
        String sql = "SELECT * FROM analysis_history WHERE service_name = ? ORDER BY created_at DESC LIMIT ? OFFSET ?";
        int offset = (page - 1) * size;
        return jdbcTemplate.query(sql, ROW_MAPPER, serviceName, size, offset);
    }

    /**
     * 获取去重后的服务名称列表
     */
    public List<String> listServices() {
        String sql = "SELECT DISTINCT service_name FROM analysis_history WHERE service_name IS NOT NULL ORDER BY service_name";
        return jdbcTemplate.queryForList(sql, String.class);
    }

    /**
     * 统计总记录数
     */
    public long count() {
        String sql = "SELECT COUNT(*) FROM analysis_history";
        Long result = jdbcTemplate.queryForObject(sql, Long.class);
        return result != null ? result : 0L;
    }

    /**
     * 按服务名称统计记录数
     */
    public long countByService(String serviceName) {
        String sql = "SELECT COUNT(*) FROM analysis_history WHERE service_name = ?";
        Long result = jdbcTemplate.queryForObject(sql, Long.class, serviceName);
        return result != null ? result : 0L;
    }

    /**
     * RowMapper：数据库行 → AnalysisHistory 对象
     */
    private static final RowMapper<AnalysisHistory> ROW_MAPPER = (rs, rowNum) -> AnalysisHistory.builder()
            .id(rs.getLong("id"))
            .sessionId(rs.getString("session_id"))
            .serviceName(rs.getString("service_name"))
            .sourceType(rs.getString("source_type"))
            .stackTrace(rs.getString("stack_trace"))
            .exceptionType(rs.getString("exception_type"))
            .diagnosis(rs.getString("diagnosis"))
            .tokenPrompt(rs.getInt("token_prompt"))
            .tokenCompletion(rs.getInt("token_completion"))
            .tokenTotal(rs.getInt("token_total"))
            .latencyMs(rs.getLong("latency_ms"))
            .rawResponse(rs.getString("raw_response"))
            .createdAt(toLocalDateTime(rs.getTimestamp("created_at")))
            .updatedAt(toLocalDateTime(rs.getTimestamp("updated_at")))
            .build();

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp != null ? timestamp.toLocalDateTime() : null;
    }
}
