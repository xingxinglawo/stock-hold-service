package portfolio.stock;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:teststock;DB_CLOSE_DELAY=-1", "inventory.sweep-ms=900000"})
@AutoConfigureMockMvc
class InventoryTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired DemoClock clock;

    @TestConfiguration
    static class Config {
        @Bean @Primary DemoClock testingClock() { return new DemoClock(); }
    }

    static class DemoClock extends Clock {
        private volatile Instant timestamp = Instant.parse("2026-12-01T02:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(timestamp, zone); }
        @Override public Instant instant() { return timestamp; }
        void addSeconds(int seconds) { timestamp = timestamp.plusSeconds(seconds); }
    }

    @BeforeEach
    void reset() {
        db.update("DELETE FROM hold_allocation");
        db.update("DELETE FROM stock_hold");
        db.update("UPDATE stock_level SET on_hand=CASE WHEN warehouse='EAST' THEN 5 ELSE 7 END, reserved_qty=0");
    }

    @Test
    void singleWarehousePreferredAndThenSplit() throws Exception {
        hold("A",6,60).andExpect(status().isCreated()).andExpect(jsonPath("$.allocations.length()").value(1))
            .andExpect(jsonPath("$.allocations[0].warehouse").value("WEST"));
        hold("B",6,60).andExpect(status().isCreated()).andExpect(jsonPath("$.allocations.length()").value(2))
            .andExpect(jsonPath("$.allocations[0].quantity").value(5))
            .andExpect(jsonPath("$.allocations[1].quantity").value(1));
        hold("C",1,60).andExpect(status().isConflict());
    }

    @Test
    void replayDoesNotReserveTwiceAndTerminalActionsAreIdempotent() throws Exception {
        hold("A",6,60).andExpect(status().isCreated());
        hold("A",6,60).andExpect(status().isOk());
        hold("A",5,60).andExpect(status().isConflict());
        assertEquals(6, total("reserved_qty"));
        for (int i=0; i<2; i++) mvc.perform(post("/holds/A/confirm")).andExpect(status().isOk());
        mvc.perform(delete("/holds/A")).andExpect(status().isConflict());
        assertEquals(6, total("on_hand"));
        assertEquals(0, total("reserved_qty"));
    }

    @Test
    void expirationIsCommittedEvenWhenConfirmationConflicts() throws Exception {
        hold("PAST",12,1).andExpect(status().isCreated());
        clock.addSeconds(1);
        mvc.perform(post("/holds/PAST/confirm")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.state").value("EXPIRED"));
        assertEquals(0,total("reserved_qty"));
        hold("NEXT",12,60).andExpect(status().isCreated());
        mvc.perform(delete("/holds/NEXT")).andExpect(status().isOk()).andExpect(jsonPath("$.state").value("CANCELLED"));
        assertEquals(12,total("on_hand"));
    }

    @Test
    void twoConcurrentOrdersCannotUseTheSameUnits() throws Exception {
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> a = () -> race(barrier,"A");
            Callable<Integer> b = () -> race(barrier,"B");
            var first = pool.submit(a);
            var second = pool.submit(b);
            assertEquals(List.of(201,409), List.of(first.get(8,TimeUnit.SECONDS),second.get(8,TimeUnit.SECONDS)).stream().sorted().toList());
            assertEquals(8,total("reserved_qty"));
        } finally {
            pool.shutdownNow();
        }
    }

    private int race(CyclicBarrier barrier,String order) throws Exception {
        barrier.await(4,TimeUnit.SECONDS);
        return hold(order,8,60).andReturn().getResponse().getStatus();
    }

    private int total(String column) {
        return db.queryForObject("SELECT SUM(" + column + ") FROM stock_level", Integer.class);
    }

    private ResultActions hold(String order, int quantity, int ttl) throws Exception {
        return mvc.perform(put("/holds/{order}",order).contentType("application/json")
            .content("""
                {"sku":"DEMO-SKU","quantity":%d,"ttlSeconds":%d}
                """.formatted(quantity,ttl)));
    }
}
