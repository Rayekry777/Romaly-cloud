package com.roamly.identity.repository;

import com.roamly.identity.entity.AdminUser;
import com.roamly.identity.enums.AdminRole;
import com.roamly.identity.enums.AdminStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

/** 在identity自有表执行治理查询，显式列清单不读取密码摘要。 */
@Repository
public class AdminUserRepository {
    private static final String COLUMNS = "id,username,display_name,role,status,force_password_change,"
        + "last_login_time,version,create_time,update_time";
    private static final BeanPropertyRowMapper<AdminUser> ROW = new BeanPropertyRowMapper<>(AdminUser.class);
    private final JdbcTemplate jdbc;

    public AdminUserRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 使用同一筛选条件统计数量，并按主键升序取得指定页；所有值均绑定参数。 */
    public AdminPage findPage(String keyword, AdminRole role, AdminStatus status, int page, int size) {
        StringBuilder where = new StringBuilder(" FROM admin_user WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (StringUtils.hasText(keyword)) {
            where.append(" AND (username LIKE ? OR display_name LIKE ?)");
            String pattern = "%" + keyword.trim() + "%";
            args.add(pattern); args.add(pattern);
        }
        if (role != null) { where.append(" AND role=?"); args.add(role.name()); }
        if (status != null) { where.append(" AND status=?"); args.add(status.name()); }
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        long offset = ((long) page - 1) * size;
        if (offset >= total) return new AdminPage(List.of(), total);
        args.add(size); args.add(offset);
        List<AdminUser> items = jdbc.query("SELECT " + COLUMNS + where + " ORDER BY id ASC LIMIT ? OFFSET ?",
            ROW, args.toArray());
        return new AdminPage(items, total);
    }

    /** 按主键读取受控资料，不存在时返回空值。 */
    public Optional<AdminUser> findById(Long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM admin_user WHERE id=?", ROW, id).stream().findFirst();
    }

    /** 仅用于本服务内部的分页结果，不作为HTTP模型。 */
    public record AdminPage(List<AdminUser> items, long total) {
        public AdminPage { items = List.copyOf(items); }
    }
}
