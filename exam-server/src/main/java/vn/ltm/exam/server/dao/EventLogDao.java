package vn.ltm.exam.server.dao;

import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

public class EventLogDao {
    private final Database db;

    public EventLogDao(Database db) {
        this.db = db;
    }

    public void insert(Long examId, String actorType, String actorId, String eventType,
                       String detail, String ip, long createdAt) {
        String sql = "INSERT INTO event_logs(exam_id, actor_type, actor_id, event_type, detail, ip_address, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, examId);
            ps.setString(2, actorType);
            ps.setString(3, actorId);
            ps.setString(4, eventType);
            ps.setString(5, detail);
            ps.setString(6, ip);
            ps.setLong(7, createdAt);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }
}
