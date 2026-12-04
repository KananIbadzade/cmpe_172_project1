ALTER TABLE availability_slots ADD COLUMN withdrawn_at TIMESTAMPTZ;

-- Keep old slots for appointment history while allowing advisors to publish that time again.
ALTER TABLE availability_slots DROP CONSTRAINT uq_provider_slot;
CREATE UNIQUE INDEX uq_provider_slot
    ON availability_slots(provider_id, start_time) WHERE withdrawn_at IS NULL;
