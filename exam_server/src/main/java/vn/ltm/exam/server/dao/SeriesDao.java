package vn.ltm.exam.server.dao;

import vn.ltm.exam.common.dto.Dtos.SeriesDto;
import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** Kỳ thi (nhóm các phòng thi). */
public class SeriesDao {
    private final Database db;

    public SeriesDao(Database db) {
        this.db = db;
    }

    public long create(String name, long adminId, long now) {
        String sql = "INSERT INTO exam_series(name, created_by, created_at) VALUES (?,?,?)";
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setLong(2, adminId);
            ps.setLong(3, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public boolean exists(long id) {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM exam_series WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public List<SeriesDto> list() {
        String sql = "SELECT s.id, s.name, s.created_at, COUNT(e.id) FROM exam_series s "
                + "LEFT JOIN exams e ON e.series_id = s.id GROUP BY s.id, s.name, s.created_at ORDER BY s.id DESC";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<SeriesDto> list = new ArrayList<>();
            while (rs.next()) list.add(new SeriesDto(rs.getLong(1), rs.getString(2), rs.getInt(4), rs.getLong(3)));
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }
}
