-- 规格：B01 equipment_bom；Q-558①确认数量可空、非负且允许零。
-- 已执行的建表迁移保持原样；不自动修复或舍入既有数量。
ALTER TABLE asset.equipment_bom
    ADD CONSTRAINT ck_equipment_bom_nonnegative CHECK (
        (qty IS NULL OR qty >= 0)
        AND (min_stock_qty IS NULL OR min_stock_qty >= 0)
    );
