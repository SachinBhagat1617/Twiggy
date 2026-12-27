ALTER TABLE orders
    ADD COLUMN demo_delivery_stage VARCHAR(16),
    ADD COLUMN demo_delivered_at TIMESTAMP(6) WITH TIME ZONE,
    ADD CONSTRAINT chk_orders_demo_delivery_stage CHECK (
        demo_delivery_stage IN ('ACCEPTED', 'PREPARING', 'OUT_FOR_DELIVERY', 'DELIVERED')
    ),
    ADD CONSTRAINT chk_orders_demo_delivered_at CHECK (
        COALESCE(demo_delivery_stage = 'DELIVERED', FALSE) = (demo_delivered_at IS NOT NULL)
    );
