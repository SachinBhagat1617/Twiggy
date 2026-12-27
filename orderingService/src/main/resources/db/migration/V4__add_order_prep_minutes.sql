ALTER TABLE orders
    ADD COLUMN prep_minutes INTEGER
        CHECK (prep_minutes >= 0 AND prep_minutes <= eta_minutes);
