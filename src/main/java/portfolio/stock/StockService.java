package portfolio.stock;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class StockService {
    enum State { HELD, CONFIRMED, CANCELLED, EXPIRED }
    record Allocation(String warehouse, int quantity) {}
    record Stock(String warehouse, int onHand, int reserved, int available) {}
    record Hold(String order, String sku, int quantity, Instant expiresAt, State state, List<Allocation> allocations) {}
    record Created(Hold hold, boolean created) {}
    private record Summary(String order, String sku, int quantity, int ttl, long expire, State state) {}

    private final JdbcTemplate db;
    private final Clock clock;

    StockService(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    @Transactional
    public Created create(String order, String sku, int quantity, int ttl) {
        lock(sku);
        long now = clock.millis();
        expire(sku, now);
        Summary old = lookup(order);
        if (old != null) {
            if (!old.sku().equals(sku) || old.quantity() != quantity || old.ttl() != ttl) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Order ID already has different input");
            }
            return new Created(toHold(old), false);
        }

        List<Allocation> allocations = allocate(loadStock(sku), quantity);
        long deadline = now + ttl * 1000L;
        db.update("INSERT INTO stock_hold VALUES (?, ?, ?, ?, ?, 'HELD')", order, sku, quantity, ttl, deadline);
        for (var allocation : allocations) {
            db.update("INSERT INTO hold_allocation VALUES (?, ?, ?)", order, allocation.warehouse(), allocation.quantity());
            db.update("UPDATE stock_level SET reserved_qty=reserved_qty+? WHERE sku=? AND warehouse=?",
                allocation.quantity(), sku, allocation.warehouse());
        }
        return new Created(toHold(require(order)), true);
    }

    @Transactional
    public Hold get(String order) {
        Summary initial = require(order);
        lock(initial.sku());
        expire(initial.sku(), clock.millis());
        return toHold(require(order));
    }

    @Transactional
    public Hold finish(String order, State target) {
        Summary initial = require(order);
        lock(initial.sku());
        expire(initial.sku(), clock.millis());
        Summary current = require(order);
        if (current.state() == State.HELD) updateHeld(current, target);
        return toHold(require(order));
    }

    @Transactional
    public List<Stock> stock(String sku) {
        lock(sku);
        expire(sku, clock.millis());
        return loadStock(sku);
    }

    List<String> skusWithExpirations() {
        return db.queryForList("""
            SELECT DISTINCT sku FROM stock_hold WHERE state='HELD' AND expires_at<=? ORDER BY sku
            """, String.class, clock.millis());
    }

    private void lock(String sku) {
        if (db.queryForList("SELECT sku FROM sku_lock WHERE sku=? FOR UPDATE", String.class, sku).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown SKU");
        }
    }

    private void expire(String sku, long now) {
        var elapsed = db.query("""
            SELECT * FROM stock_hold WHERE sku=? AND state='HELD' AND expires_at<=? ORDER BY order_id
            """, (row, index) -> summary(row), sku, now);
        for (var item : elapsed) updateHeld(item, State.EXPIRED);
    }

    private void updateHeld(Summary hold, State result) {
        for (var allocation : allocations(hold.order(), hold.sku())) {
            int debit = result == State.CONFIRMED ? allocation.quantity() : 0;
            db.update("""
                UPDATE stock_level SET reserved_qty=reserved_qty-?, on_hand=on_hand-?
                WHERE sku=? AND warehouse=?
                """, allocation.quantity(), debit, hold.sku(), allocation.warehouse());
        }
        db.update("UPDATE stock_hold SET state=? WHERE order_id=?", result.name(), hold.order());
    }

    private Summary require(String order) {
        Summary row = lookup(order);
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown order");
        return row;
    }

    private Summary lookup(String order) {
        return db.query("SELECT * FROM stock_hold WHERE order_id=?", (row, index) -> summary(row), order)
            .stream().findFirst().orElse(null);
    }

    private static Summary summary(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Summary(row.getString("order_id"), row.getString("sku"), row.getInt("quantity"),
            row.getInt("ttl_seconds"), row.getLong("expires_at"), State.valueOf(row.getString("state")));
    }

    private Hold toHold(Summary row) {
        return new Hold(row.order(), row.sku(), row.quantity(), Instant.ofEpochMilli(row.expire()),
            row.state(), allocations(row.order(), row.sku()));
    }

    private List<Allocation> allocations(String order, String sku) {
        return db.query("""
            SELECT a.warehouse,a.quantity FROM hold_allocation a
            JOIN stock_level s ON s.sku=? AND s.warehouse=a.warehouse
            WHERE a.order_id=? ORDER BY s.rank_no,a.warehouse
            """, (row,index) -> new Allocation(row.getString(1), row.getInt(2)), sku, order);
    }

    private List<Stock> loadStock(String sku) {
        return db.query("""
            SELECT warehouse,on_hand,reserved_qty,on_hand-reserved_qty AS available
            FROM stock_level WHERE sku=? ORDER BY rank_no,warehouse
            """, (row,index) -> new Stock(row.getString(1), row.getInt(2), row.getInt(3), row.getInt(4)), sku);
    }

    private static List<Allocation> allocate(List<Stock> stocks, int quantity) {
        for (Stock stock : stocks) {
            if (stock.available() >= quantity) return List.of(new Allocation(stock.warehouse(), quantity));
        }
        List<Allocation> result = new ArrayList<>();
        int remaining = quantity;
        for (Stock stock : stocks) {
            int taken = Math.min(remaining, stock.available());
            if (taken > 0) result.add(new Allocation(stock.warehouse(), taken));
            remaining -= taken;
            if (remaining == 0) return result;
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient stock");
    }
}
