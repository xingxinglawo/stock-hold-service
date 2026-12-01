CREATE TABLE IF NOT EXISTS sku_lock (
    sku VARCHAR(32) PRIMARY KEY
);
CREATE TABLE IF NOT EXISTS stock_level (
    sku VARCHAR(32) NOT NULL REFERENCES sku_lock(sku),
    warehouse VARCHAR(32) NOT NULL,
    rank_no INTEGER NOT NULL,
    on_hand INTEGER NOT NULL CHECK(on_hand >= 0),
    reserved_qty INTEGER NOT NULL CHECK(reserved_qty >= 0 AND reserved_qty <= on_hand),
    PRIMARY KEY(sku, warehouse)
);
CREATE TABLE IF NOT EXISTS stock_hold (
    order_id VARCHAR(32) PRIMARY KEY,
    sku VARCHAR(32) NOT NULL REFERENCES sku_lock(sku),
    quantity INTEGER NOT NULL CHECK(quantity > 0),
    ttl_seconds INTEGER NOT NULL CHECK(ttl_seconds > 0),
    expires_at BIGINT NOT NULL,
    state VARCHAR(12) NOT NULL CHECK(state IN ('HELD','CONFIRMED','CANCELLED','EXPIRED'))
);
CREATE INDEX IF NOT EXISTS idx_sku_hold_time ON stock_hold(sku,state,expires_at);
CREATE TABLE IF NOT EXISTS hold_allocation (
    order_id VARCHAR(32) NOT NULL REFERENCES stock_hold(order_id),
    warehouse VARCHAR(32) NOT NULL,
    quantity INTEGER NOT NULL CHECK(quantity > 0),
    PRIMARY KEY(order_id,warehouse)
);
INSERT INTO sku_lock SELECT 'DEMO-SKU' WHERE NOT EXISTS (SELECT 1 FROM sku_lock WHERE sku='DEMO-SKU');
INSERT INTO stock_level SELECT 'DEMO-SKU','EAST',1,5,0 WHERE NOT EXISTS
    (SELECT 1 FROM stock_level WHERE sku='DEMO-SKU' AND warehouse='EAST');
INSERT INTO stock_level SELECT 'DEMO-SKU','WEST',2,7,0 WHERE NOT EXISTS
    (SELECT 1 FROM stock_level WHERE sku='DEMO-SKU' AND warehouse='WEST');
